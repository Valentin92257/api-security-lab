package lab.control.runner;

import lab.control.fixture.model.*;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Детерминированный (от {@code seed}) генератор набора легитимных сессий из {@link BenignProfile}.
 * <br>
 * Гарантирует идентичный план для пары {@code VULNERABLE}/{@code PROTECTED}, изоляцию от атакующих
 * акторов фикстуры, соблюдение бюджета шагов и безопасные пределы по числу 401/логинов на один IP.
 */
@Component
public class BenignSessionGenerator {
    public static final int MIN_STEP_BUDGET = 3;
    static final int MAX_FAILED_LOGINS_PER_IP = 7;
    static final int MAX_LOGINS_PER_IP = 10;

    private static final long BENIGN_SEED_SALT = 0x6A09E667F3BCC908L;
    private static final int FIRST_CLIENT_OCTET = 10;

    public List<BenignSession> generate(FixtureManifest manifest, int seed, int maxSteps) {
        return generate(manifest, Set.of(), seed, maxSteps);
    }

    public List<BenignSession> generate(FixtureManifest manifest, Collection<String> families, int seed, int maxSteps) {
        Objects.requireNonNull(manifest);
        if (seed < 0) {
            throw new IllegalArgumentException("Seed must be non-negative: " + seed);
        }
        if (maxSteps < MIN_STEP_BUDGET || maxSteps > RunContext.MAX_STEPS) {
            throw new IllegalArgumentException("Benign step budget must be in "
                    + MIN_STEP_BUDGET + ".." + RunContext.MAX_STEPS);
        }
        List<String> targetFamilies = families == null ? List.of() : families.stream().distinct().sorted().toList();
        Context ctx = new Context(manifest, seed);

        List<BenignProfile> prioritized = new ArrayList<>();
        List<BenignProfile> remaining = new ArrayList<>();
        for (BenignProfile profile : BenignProfile.values()) {
            if (profile == BenignProfile.CHECKOUT_TECHNICAL_RETRY
                    && !targetFamilies.isEmpty() && !targetFamilies.contains("REPLAY")) {
                continue;
            }
            boolean matches = !targetFamilies.isEmpty()
                    && profile.relevantFamilies().stream().anyMatch(targetFamilies::contains);
            if (matches) {
                prioritized.add(profile);
            } else {
                remaining.add(profile);
            }
        }
        Collections.shuffle(prioritized, ctx.rnd);
        Collections.shuffle(remaining, ctx.rnd);

        List<BenignProfile> ordered = new ArrayList<>(BenignProfile.values().length);
        ordered.addAll(prioritized);
        ordered.addAll(remaining);

        List<BenignSession> plan = new ArrayList<>();
        Map<String, Integer> failedLoginsByIp = new HashMap<>();
        Map<String, Integer> totalLoginsByIp = new HashMap<>();
        int usedSteps = 0;

        for (BenignProfile profile : ordered) {
            List<BenignSession> candidate = profile.build(ctx, resolveFamily(profile, targetFamilies));
            int candidateSteps = candidate.stream().mapToInt(s -> s.actions().size()).sum();
            if (usedSteps + candidateSteps > maxSteps) {
                continue;
            }
            if (!tryRecordIpUsage(candidate, failedLoginsByIp, totalLoginsByIp)) {
                continue;
            }
            plan.addAll(candidate);
            usedSteps += candidateSteps;
        }

        if (plan.isEmpty()) {
            FixtureUser user = ctx.user(FixtureUserRole.EMPTY_CART_USER);
            FixtureProduct product = ctx.randomPublishedProduct();
            String fallbackFamily = targetFamilies.isEmpty() ? null : targetFamilies.getFirst();
            plan.add(BenignSession.shopper(
                            ctx.nextClientIp(), user.login(), user.password(), "", product.id(), 1)
                    .withFamily(fallbackFamily));
        }
        return List.copyOf(plan);
    }

    private static String resolveFamily(BenignProfile profile, List<String> targetFamilies) {
        if (targetFamilies.isEmpty()) {
            return null;
        }
        for (String family : targetFamilies) {
            if (profile.relevantFamilies().contains(family)) {
                return family;
            }
        }
        return targetFamilies.getFirst();
    }

    private static boolean tryRecordIpUsage(List<BenignSession> candidate,
                                            Map<String, Integer> failedByIp,
                                            Map<String, Integer> totalByIp) {
        Map<String, Integer> addedFailed = new HashMap<>();
        Map<String, Integer> addedTotal = new HashMap<>();
        for (BenignSession session : candidate) {
            for (BenignAction action : session.actions()) {
                if (action instanceof BenignAction.Login login) {
                    addedTotal.merge(session.clientIp(), 1, Integer::sum);
                    if (login.expectedStatuses().contains(401)) {
                        addedFailed.merge(session.clientIp(), 1, Integer::sum);
                    }
                }
            }
        }
        for (var entry : addedTotal.entrySet()) {
            int total = totalByIp.getOrDefault(entry.getKey(), 0) + entry.getValue();
            int failed = failedByIp.getOrDefault(entry.getKey(), 0) + addedFailed.getOrDefault(entry.getKey(), 0);
            if (total > MAX_LOGINS_PER_IP || failed > MAX_FAILED_LOGINS_PER_IP) {
                return false;
            }
        }
        addedTotal.forEach((ip, count) -> totalByIp.merge(ip, count, Integer::sum));
        addedFailed.forEach((ip, count) -> failedByIp.merge(ip, count, Integer::sum));
        return true;
    }

    record SyntheticAccount(String login, String password, String name, String email) {
        @Override
        public String toString() {
            return "SyntheticAccount[login=" + login + "]";
        }
    }

    static final class Context {
        private final FixtureManifest manifest;
        private final int seed;
        private final Random rnd;
        private final List<FixtureProduct> publishedProducts;
        private final Set<String> existingLogins;
        private final Set<String> existingCouponCodes;
        private int ipSequence = FIRST_CLIENT_OCTET;
        private int syntheticSequence;
        private int keySequence;

        Context(FixtureManifest manifest, int seed) {
            this.manifest = manifest;
            this.seed = seed;
            this.rnd = new Random(Integer.toUnsignedLong(seed) ^ BENIGN_SEED_SALT);
            this.publishedProducts = manifest.products().stream()
                    .filter(FixtureProduct::published)
                    .toList();
            if (this.publishedProducts.isEmpty()) {
                throw new IllegalArgumentException("Fixture manifest has no published products");
            }
            this.existingLogins = manifest.users().stream()
                    .map(FixtureUser::login)
                    .collect(Collectors.toUnmodifiableSet());
            this.existingCouponCodes = manifest.coupons().stream()
                    .map(c -> c.code().toUpperCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
        }

        FixtureUser user(FixtureUserRole role) {
            List<FixtureUser> users = manifest.usersByRole(role);
            if (users.isEmpty()) {
                throw new IllegalStateException("Missing fixture user for role: " + role);
            }
            return users.getFirst();
        }

        long benignOrderId() {
            return manifest.bola().benignOwnOrder().id();
        }

        FixtureCoupon coupon(FixtureCoupon.Kind kind) {
            return manifest.couponByKind(kind);
        }

        FixtureProduct randomPublishedProduct() {
            return publishedProducts.get(rnd.nextInt(publishedProducts.size()));
        }

        List<FixtureProduct> distinctPublishedProducts(int count) {
            List<FixtureProduct> copy = new ArrayList<>(publishedProducts);
            Collections.shuffle(copy, rnd);
            return List.copyOf(copy.subList(0, Math.min(count, copy.size())));
        }

        <T> T pickOne(List<T> items) {
            return items.get(rnd.nextInt(items.size()));
        }

        <T> List<T> pickDistinct(List<T> items, int count) {
            List<T> copy = new ArrayList<>(items);
            Collections.shuffle(copy, rnd);
            return List.copyOf(copy.subList(0, Math.min(count, copy.size())));
        }

        String nextClientIp() {
            int octet = ipSequence++;
            if (octet > 250) {
                throw new IllegalStateException("Benign IP pool exhausted");
            }
            return "198.51.100." + octet;
        }

        SyntheticAccount nextSyntheticAccount() {
            int seq = ++syntheticSequence;
            String login = "bg_" + seed + "_" + seq;
            String password = "bg" + seed + "_p" + seq + "_" + Long.toUnsignedString(rnd.nextLong(), 36);
            if (password.length() > 48) {
                password = password.substring(0, 48);
            }
            return new SyntheticAccount(login, password, "Benign User " + seq, login + "@example.com");
        }

        String nextIdempotencyKey(String tag) {
            return "benign-" + tag + "-" + seed + "-" + (++keySequence) + "-"
                    + Long.toUnsignedString(rnd.nextLong(), 36);
        }

        String wrongPassword(String actualPassword, int attemptIndex) {
            String candidate = "typo_" + seed + "_" + attemptIndex + "_" + Long.toUnsignedString(rnd.nextLong(), 36);
            if (candidate.length() > 48) {
                candidate = candidate.substring(0, 48);
            }
            return candidate.equals(actualPassword) ? candidate + "_x" : candidate;
        }

        String typoLogin(String actualLogin) {
            String candidate = actualLogin.length() > 4
                    ? actualLogin.substring(0, actualLogin.length() - 1)
                    : actualLogin + "_x";
            int suffix = 1;
            while (existingLogins.contains(candidate) || candidate.length() < 3) {
                candidate = "typo_u_" + suffix++;
            }
            return candidate;
        }

        String malformedEmail(String login) {
            return rnd.nextBoolean() ? login + "@localhost" : login + "_at_example.com";
        }

        String unknownCouponCode(int attemptIndex) {
            String candidate = "PROMO_TYPO_" + (attemptIndex + 1);
            int suffix = 1;
            while (existingCouponCodes.contains(candidate)) {
                candidate = "NO_COUPON_" + suffix++;
            }
            return candidate;
        }

        String firstWord(String name) {
            int space = name.indexOf(' ');
            return space > 0 ? name.substring(0, space) : name;
        }

        int nextInt(int bound) {
            return rnd.nextInt(bound);
        }

        boolean nextBoolean() {
            return rnd.nextBoolean();
        }
    }
}
