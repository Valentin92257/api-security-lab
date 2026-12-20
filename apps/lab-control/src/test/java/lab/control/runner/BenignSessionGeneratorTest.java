package lab.control.runner;

import lab.contracts.json.ContractJsonCodec;
import lab.control.fixture.FixtureGenerator;
import lab.control.fixture.model.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BenignSessionGeneratorTest {
    private static final Instant BASE_TIME = Instant.parse("2026-10-25T12:00:00Z");

    private final FixtureManifest manifest = new FixtureGenerator(new ContractJsonCodec()).generate(42, BASE_TIME);
    private final BenignSessionGenerator generator = new BenignSessionGenerator();

    @Test
    void generatesDeterministicPlanAndCoversAllProfilesWithinBudget() {
        List<BenignSession> first = generator.generate(
                manifest, Set.of("CREDENTIAL_STUFFING", "BOLA", "REPLAY"), 42, 120);
        List<BenignSession> second = generator.generate(
                manifest, Set.of("CREDENTIAL_STUFFING", "BOLA", "REPLAY"), 42, 120);
        List<BenignSession> otherSeed = generator.generate(
                manifest, Set.of("CREDENTIAL_STUFFING", "BOLA", "REPLAY"), 99, 120);
        List<BenignSession> withoutReplay = generator.generate(
                manifest, Set.of("CREDENTIAL_STUFFING", "BOLA"), 42, 120);

        assertThat(first).isEqualTo(second);
        assertThat(first).isNotEqualTo(otherSeed);
        assertThat(withoutReplay).extracting(BenignSession::profile)
                .doesNotContain(BenignProfile.CHECKOUT_TECHNICAL_RETRY.id());

        Set<String> expectedProfiles = Set.of(
                BenignProfile.FULL_SHOPPER.id(),
                BenignProfile.FORGOT_PASSWORD.id(),
                BenignProfile.LOGIN_TYPO.id(),
                BenignProfile.REGISTER_EMAIL_TYPO.id(),
                BenignProfile.SHARED_OFFICE_NAT.id(),
                BenignProfile.IMPATIENT_RELOAD.id(),
                BenignProfile.RETURNING_CUSTOMER.id(),
                BenignProfile.SPECIAL_CHARS_SEARCH.id(),
                BenignProfile.COUPON_TRIAL_AND_CHECKOUT.id(),
                BenignProfile.CHECKOUT_TECHNICAL_RETRY.id());
        assertThat(first).extracting(BenignSession::profile).containsAll(expectedProfiles);
        assertThat(first).allSatisfy(s -> assertThat(s.family()).isIn("CREDENTIAL_STUFFING", "BOLA", "REPLAY"));
        assertThat(first).filteredOn(s -> BenignProfile.FORGOT_PASSWORD.id().equals(s.profile()))
                .allSatisfy(s -> assertThat(s.family()).isEqualTo("CREDENTIAL_STUFFING"));
        assertThat(first).filteredOn(s -> BenignProfile.RETURNING_CUSTOMER.id().equals(s.profile()))
                .allSatisfy(s -> assertThat(s.family()).isEqualTo("BOLA"));
        assertThat(first).filteredOn(s -> BenignProfile.CHECKOUT_TECHNICAL_RETRY.id().equals(s.profile()))
                .allSatisfy(s -> assertThat(s.family()).isEqualTo("REPLAY"));
        assertThat(first).filteredOn(s -> BenignProfile.FULL_SHOPPER.id().equals(s.profile()))
                .singleElement().satisfies(s -> assertThat(s.family()).isEqualTo("BOLA"));
        assertThat(otherSeed).filteredOn(s -> BenignProfile.FULL_SHOPPER.id().equals(s.profile()))
                .singleElement().satisfies(s -> assertThat(s.family()).isEqualTo("BOLA"));
        assertThat(totalSteps(first)).isLessThanOrEqualTo(120);
    }

    @Test
    void enforcesActorIsolationAndRateLimitsAcrossMultipleSeeds() {
        Set<FixtureUserRole> benignRoles = Set.of(
                FixtureUserRole.CS_BENIGN,
                FixtureUserRole.BOLA_BENIGN,
                FixtureUserRole.EMPTY_CART_USER,
                FixtureUserRole.BENIGN_CHECKOUT_USER);
        Set<String> attackLogins = manifest.users().stream()
                .filter(u -> !benignRoles.contains(u.role()))
                .map(FixtureUser::login)
                .collect(Collectors.toSet());
        Set<Long> forbiddenOrderIds = manifest.bola().victimOrders().stream()
                .map(FixtureOrder::id)
                .collect(Collectors.toSet());
        forbiddenOrderIds.add(manifest.bola().attackerOwnOrder().id());
        forbiddenOrderIds.add(manifest.bola().missingOrderId());
        String lastUseCoupon = manifest.couponByKind(FixtureCoupon.Kind.LAST_USE).code();
        String exhaustedCoupon = manifest.couponByKind(FixtureCoupon.Kind.EXHAUSTED).code();
        String emptyCartLogin = manifest.usersByRole(FixtureUserRole.EMPTY_CART_USER).getFirst().login();

        boolean sawThreeWrongPasswordAttempts = false;
        boolean sawFewerWrongPasswordAttempts = false;

        for (int seed = 0; seed < 25; seed++) {
            List<BenignSession> sessions = generator.generate(manifest, seed, 120);
            Map<String, Integer> failedByIp = new HashMap<>();
            Map<String, Integer> loginsByIp = new HashMap<>();
            int emptyCartLogins = 0;

            for (BenignSession session : sessions) {
                assertThat(session.clientIp()).startsWith("198.51.100.").isNotEqualTo("192.0.2.1");
                int session401 = 0;
                for (BenignAction action : session.actions()) {
                    if (action instanceof BenignAction.Login login) {
                        assertThat(attackLogins).doesNotContain(login.login());
                        loginsByIp.merge(session.clientIp(), 1, Integer::sum);
                        if (login.expectedStatuses().contains(401)) {
                            failedByIp.merge(session.clientIp(), 1, Integer::sum);
                            session401++;
                        }
                        if (emptyCartLogin.equals(login.login())) {
                            emptyCartLogins++;
                            assertThat(login.expectedStatuses()).doesNotContain(401);
                        }
                    } else if (action instanceof BenignAction.Register register) {
                        assertThat(attackLogins).doesNotContain(register.login());
                    } else if (action instanceof BenignAction.SelectCoupon coupon) {
                        assertThat(coupon.code()).isNotIn(lastUseCoupon, exhaustedCoupon);
                    } else if (action instanceof BenignAction.GetOrder order && order.orderId() != null) {
                        assertThat(forbiddenOrderIds).doesNotContain(order.orderId());
                    }
                }
                if (BenignProfile.FORGOT_PASSWORD.id().equals(session.profile())) {
                    BenignAction.Login finalLogin = session.actions().stream()
                            .filter(BenignAction.Login.class::isInstance)
                            .map(BenignAction.Login.class::cast)
                            .reduce((_, second) -> second)
                            .orElseThrow();
                    if (session401 == 3) {
                        sawThreeWrongPasswordAttempts = true;
                        assertThat(finalLogin.expectedStatuses()).containsExactlyInAnyOrder(200, 429);
                    } else {
                        sawFewerWrongPasswordAttempts = true;
                        assertThat(finalLogin.expectedStatuses()).containsExactly(200);
                    }
                }
            }

            assertThat(emptyCartLogins).isLessThanOrEqualTo(1);
            assertThat(sessions).filteredOn(s -> s.actions().stream()
                            .anyMatch(a -> a instanceof BenignAction.Login l && emptyCartLogin.equals(l.login())))
                    .allSatisfy(s -> assertThat(s.actions()).noneMatch(a ->
                            a instanceof BenignAction.SetCartItem
                                    || a instanceof BenignAction.SelectCoupon
                                    || a instanceof BenignAction.Checkout));
            assertThat(failedByIp.values()).allSatisfy(count ->
                    assertThat(count).isLessThanOrEqualTo(BenignSessionGenerator.MAX_FAILED_LOGINS_PER_IP));
            assertThat(loginsByIp.values()).allSatisfy(count ->
                    assertThat(count).isLessThanOrEqualTo(BenignSessionGenerator.MAX_LOGINS_PER_IP));

            List<BenignSession> natSessions = sessions.stream()
                    .filter(s -> BenignProfile.SHARED_OFFICE_NAT.id().equals(s.profile()))
                    .toList();
            assertThat(natSessions).hasSize(3);
            assertThat(natSessions).extracting(BenignSession::clientIp).containsOnly(natSessions.getFirst().clientIp());
            String natIp = natSessions.getFirst().clientIp();
            assertThat(failedByIp.get(natIp)).isBetween(5, 6);
            assertThat(loginsByIp.get(natIp)).isBetween(8, 9);
        }

        assertThat(sawThreeWrongPasswordAttempts).isTrue();
        assertThat(sawFewerWrongPasswordAttempts).isTrue();
    }

    @Test
    void prioritizesRequestedFamiliesAndFallsBackToMinimalShopperForTinyBudget() {
        List<BenignSession> bolaFocused = generator.generate(manifest, Set.of("BOLA"), 42, 18);
        assertThat(totalSteps(bolaFocused)).isLessThanOrEqualTo(18);
        assertThat(bolaFocused).extracting(BenignSession::profile)
                .containsAnyOf(BenignProfile.RETURNING_CUSTOMER.id(), BenignProfile.IMPATIENT_RELOAD.id());
        assertThat(bolaFocused).allSatisfy(session -> assertThat(session.family()).isEqualTo("BOLA"));

        List<BenignSession> minimal = generator.generate(manifest, Set.of("CREDENTIAL_STUFFING"), 42, 3);
        assertThat(minimal).singleElement().satisfies(session -> {
            assertThat(session.profile()).isEqualTo("shopper");
            assertThat(session.family()).isEqualTo("CREDENTIAL_STUFFING");
            assertThat(session.actions()).hasSize(3);
        });
    }

    @Test
    void rejectsInvalidGeneratorArguments() {
        assertThatThrownBy(() -> generator.generate(null, 42, 100))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> generator.generate(manifest, -1, 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> generator.generate(manifest, 42, 2))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> generator.generate(manifest, 42, RunContext.MAX_STEPS + 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static int totalSteps(List<BenignSession> sessions) {
        return sessions.stream().mapToInt(s -> s.actions().size()).sum();
    }
}
