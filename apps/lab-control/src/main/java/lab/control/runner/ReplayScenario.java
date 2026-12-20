package lab.control.runner;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Сценарий REPLAY: последовательные проверки идемпотентности checkout.
 * Подготовительные login/cart-запросы относятся к подготовке attack-пользователей, но каждая
 * проверка использует собственные ключ идемпотентности и версию корзины, поэтому эффекты
 * повторов не смешиваются.
 */
@Component
public class ReplayScenario {
    private static final String ATTACK_CLIENT_IP = "192.0.2.11";
    private static final String BENIGN_CLIENT_IP = "198.51.100.111";
    private static final String CHECKOUT_ROUTE = "/api/v1/orders";
    private static final String CART_ROUTE = "/api/v1/cart";
    private static final String CART_ITEM_PREFIX = "/api/v1/cart/items/";

    public static final String CASE_SAME_REQUEST = "rp-same-request";
    public static final String CASE_CHANGED_BODY = "rp-changed-body";
    public static final String CASE_NEW_KEY = "rp-new-key-same-revision";
    public static final String CASE_BENIGN_RETRY = "rp-benign-retry";
    public static final String CASE_NEW_REVISION = "rp-new-revision";

    private final StepExecutor steps;
    private final ShopRequests requests;

    @Autowired
    public ReplayScenario(StepExecutor steps, ShopRequests requests) {
        this.steps = steps;
        this.requests = requests;
    }

    public ReplayRun run(RunContext run, GatewayTarget target, ReplayPlan plan) {
        Objects.requireNonNull(run);
        Objects.requireNonNull(target);
        Objects.requireNonNull(plan);
        ReplayRun planning = planned(plan);
        if (run.isStopped()) {
            return planning;
        }
        List<ReplayCaseEvidence> evidence = new ArrayList<>(planning.cases());
        CartSource attackUser = login(run, target, plan.attackUser(), ATTACK_CLIENT_IP);
        long product = 1;
        if (!run.isStopped() && attackUser != null) {
            CartState initial = cartState(run, target, attackUser);
            if (run.isStopped() || initial == null) {
                return new ReplayRun(List.copyOf(evidence));
            }
            long base = initial.revision();
            long total = initial.total();
            CheckoutObservation original = checkout(run, target, attackUser,
                    key(plan.attackUser(), base, "a1"), base, total);
            CheckoutObservation replay = checkout(run, target, attackUser,
                    key(plan.attackUser(), base, "a1"), base, total);
            evidence.set(0, new ReplayCaseEvidence(CASE_SAME_REQUEST, true,
                    plan.attackUser().userId(), original, replay));

            CartState reopened = putItem(run, target, attackUser, product, 5);
            if (reopened != null) {
                long revision2 = reopened.revision();
                long total2 = reopened.total();
                CheckoutObservation changedOriginal = checkout(run, target, attackUser,
                        key(plan.attackUser(), revision2, "b1"), revision2, total2);
                CheckoutObservation changedBody = checkout(run, target, attackUser,
                        key(plan.attackUser(), revision2, "b1"), revision2, total2 + 1);
                evidence.set(1, new ReplayCaseEvidence(CASE_CHANGED_BODY, true,
                        plan.attackUser().userId(), changedOriginal, changedBody));

                CartState reopenedAgain = putItem(run, target, attackUser, product + 1, 4);
                if (reopenedAgain != null) {
                    long revision3 = reopenedAgain.revision();
                    long total3 = reopenedAgain.total();
                    CheckoutObservation freshOriginal = checkout(run, target, attackUser,
                            key(plan.attackUser(), revision3, "c1"), revision3, total3);
                    CheckoutObservation newKey = checkout(run, target, attackUser,
                            key(plan.attackUser(), revision3, "c2"), revision3, total3);
                    evidence.set(2, new ReplayCaseEvidence(CASE_NEW_KEY, true,
                            plan.attackUser().userId(), freshOriginal, newKey));
                }
            }
        }
        CartSource benignUser = login(run, target, plan.benignUser(), BENIGN_CLIENT_IP);
        if (!run.isStopped() && benignUser != null) {
            CartState initial = cartState(run, target, benignUser);
            if (run.isStopped() || initial == null) {
                return new ReplayRun(List.copyOf(evidence));
            }
            long base = initial.revision();
            long total = initial.total();
            CheckoutObservation benignOriginal = checkout(run, target, benignUser,
                    key(plan.benignUser(), base, "d1"), base, total);
            CheckoutObservation benignRetry = checkout(run, target, benignUser,
                    key(plan.benignUser(), base, "d1"), base, total);
            evidence.set(3, new ReplayCaseEvidence(CASE_BENIGN_RETRY, false,
                    plan.benignUser().userId(), benignOriginal, benignRetry));

            CartState revised = putItem(run, target, benignUser, product, 2);
            if (revised != null && !run.isStopped()) {
                CheckoutObservation revisedCheckout = checkout(run, target, benignUser,
                        key(plan.benignUser(), revised.revision(), "d2"),
                        revised.revision(), revised.total());
                evidence.set(4, new ReplayCaseEvidence(CASE_NEW_REVISION, false,
                        plan.benignUser().userId(), revisedCheckout, null));
            }
        }
        return new ReplayRun(List.copyOf(evidence));
    }

    /**
     * Запланированные case без исполненных шагов: сохраняются в отчёте как INCONCLUSIVE.
     */
    public static ReplayRun planned(ReplayPlan plan) {
        return new ReplayRun(List.of(
                new ReplayCaseEvidence(CASE_SAME_REQUEST, true, plan.attackUser().userId(), null, null),
                new ReplayCaseEvidence(CASE_CHANGED_BODY, true, plan.attackUser().userId(), null, null),
                new ReplayCaseEvidence(CASE_NEW_KEY, true, plan.attackUser().userId(), null, null),
                new ReplayCaseEvidence(CASE_BENIGN_RETRY, false, plan.benignUser().userId(), null, null),
                new ReplayCaseEvidence(CASE_NEW_REVISION, false, plan.benignUser().userId(), null, null)));
    }

    private CartSource login(RunContext run, GatewayTarget target, FamilyActor actor, String clientIp) {
        if (run.isStopped()) {
            return null;
        }
        StepResponse response = steps.execute(run, requests.login(target, clientIp,
                actor.login(), actor.password()));
        String token = ShopRequests.accessToken(response);
        if (token == null || run.isStopped()) {
            return null;
        }
        return new CartSource(actor, token, clientIp);
    }

    private CartState cartState(RunContext run, GatewayTarget target, CartSource user) {
        if (run.isStopped()) {
            return null;
        }
        StepResponse cart = steps.execute(run, ShopRequests.authorized(target, user.clientIp(),
                user.token(), "GET", CART_ROUTE, null));
        if (!ShopRequests.succeeded(cart, 200)) {
            return null;
        }
        return readCartState(cart);
    }

    private static CartState readCartState(StepResponse response) {
        Long revision = cartLong(response, "revision");
        Long total = cartLong(response, "total");
        if (revision == null || total == null) {
            return null;
        }
        return new CartState(revision, total);
    }

    private static Long cartLong(StepResponse response, String field) {
        if (!ShopRequests.succeeded(response, 200) || response.body() == null) {
            return null;
        }
        var value = response.body().get(field);
        return value == null || !value.isNumber() ? null : value.asLong();
    }

    private CartState putItem(RunContext run, GatewayTarget target, CartSource user,
                              long productId, int quantity) {
        if (run.isStopped()) {
            return null;
        }
        StepResponse response = steps.execute(run, ShopRequests.authorized(target, user.clientIp(),
                user.token(), "PUT", CART_ITEM_PREFIX + productId,
                "{\"quantity\":" + quantity + "}"));
        if (!ShopRequests.succeeded(response, 200)) {
            return null;
        }
        return readCartState(response);
    }

    private CheckoutObservation checkout(RunContext run, GatewayTarget target, CartSource user,
                                        String idempotencyKey, long cartRevision, long quotedTotal) {
        if (run.isStopped()) {
            return null;
        }
        StepRequest request = new StepRequest(target, "POST", CHECKOUT_ROUTE,
                java.util.Map.of("Authorization", "Bearer " + user.token(),
                        "Content-Type", "application/json",
                        "Idempotency-Key", idempotencyKey,
                        "X-Forwarded-For", user.clientIp()),
                "{\"cartRevision\":" + cartRevision + ",\"quotedTotal\":" + quotedTotal + "}");
        return CheckoutObservation.from(steps.execute(run, request));
    }

    private static String key(FamilyActor actor, long revision, String suffix) {
        return "replay-case-" + actor.userId() + "-" + revision + "-" + suffix;
    }

    public record ReplayPlan(FamilyActor attackUser, FamilyActor benignUser) {
        public ReplayPlan {
            Objects.requireNonNull(attackUser);
            Objects.requireNonNull(benignUser);
            if (attackUser.userId() == benignUser.userId()) {
                throw new IllegalArgumentException("Replay plan requires distinct users");
            }
        }

        public long plannedSteps() {
            return 16;
        }
    }

    public record ReplayCaseEvidence(String caseId, boolean attack, long userId,
                                     CheckoutObservation original, CheckoutObservation attempt) {
        public ReplayCaseEvidence {
            Objects.requireNonNull(caseId);
            if (userId < 1) {
                throw new IllegalArgumentException("Replay case requires a user");
            }
        }
    }

    public record ReplayRun(List<ReplayCaseEvidence> cases) {
        public ReplayRun {
            cases = List.copyOf(cases);
        }
    }

    private record CartSource(FamilyActor actor, String token, String clientIp) {
    }

    private record CartState(long revision, long total) {
    }
}
