package lab.control.runner;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Сценарий BUSINESS_LOGIC: последовательные проверки купонов, количества и цены,
 * а также две гонки (двойной checkout одной cartRevision и расход последнего купона
 * двумя пользователями) через ограниченную параллельную группу шагов.
 */
@Component
public class BusinessLogicScenario {
    private static final String ATTACK_CLIENT_IP = "192.0.2.12";
    private static final String RACE_CLIENT_IP_PREFIX = "192.0.2.13.";
    private static final String COUPON_ROUTE = "/api/v1/cart/coupon";
    private static final String CART_ROUTE = "/api/v1/cart";
    private static final String CART_ITEM_PREFIX = "/api/v1/cart/items/";
    private static final String CHECKOUT_ROUTE = "/api/v1/orders";

    public static final String CASE_COUPON_EXPIRED = "bl-coupon-expired";
    public static final String CASE_COUPON_EXHAUSTED = "bl-coupon-exhausted";
    public static final String CASE_COUPON_RESELECT = "bl-coupon-reselect";
    public static final String CASE_COUPON_VALID_CHECKOUT = "bl-coupon-valid-checkout";
    public static final String CASE_QUANTITY_ZERO = "bl-quantity-zero";
    public static final String CASE_QUANTITY_NEGATIVE = "bl-quantity-negative";
    public static final String CASE_QUANTITY_OVER = "bl-quantity-over";
    public static final String CASE_QUANTITY_BOUNDS = "bl-quantity-bounds";
    public static final String CASE_QUANTITY_BOUNDS_MAX = "bl-quantity-bounds-max";
    public static final String CASE_PRICE_UNDERQUOTE = "bl-price-underquote";
    public static final String CASE_CART_RACE = "bl-cart-race";
    public static final String CASE_COUPON_RACE = "bl-coupon-race";

    private final StepExecutor steps;
    private final ShopRequests requests;

    @Autowired
    public BusinessLogicScenario(StepExecutor steps, ShopRequests requests) {
        this.steps = steps;
        this.requests = requests;
    }

    public BlRun run(RunContext run, GatewayTarget target, BlPlan plan) {
        Objects.requireNonNull(run);
        Objects.requireNonNull(target);
        Objects.requireNonNull(plan);
        List<BlCaseEvidence> cases = new ArrayList<>();
        cases.add(couponCase(run, target, CASE_COUPON_EXPIRED, true,
                plan.couponExpiredUser(), plan.expiredCouponCode(), true));
        cases.add(couponCase(run, target, CASE_COUPON_EXHAUSTED, true,
                plan.couponExhaustedUser(), plan.exhaustedCouponCode(), true));
        cases.add(couponCase(run, target, CASE_COUPON_RESELECT, false,
                plan.couponReselectUser(), plan.validCouponCode(), false));
        cases.add(couponCase(run, target, CASE_COUPON_VALID_CHECKOUT, false,
                plan.couponValidUser(), plan.validCouponCode(), true));
        for (QuantityProbe probe : plan.quantityProbes()) {
            cases.add(quantityCase(run, target, probe));
        }
        cases.add(priceCase(run, target, plan));
        BlRaceEvidence cartRace = cartRace(run, target, plan);
        BlRaceEvidence couponRace = couponRace(run, target, plan);
        return new BlRun(List.copyOf(cases), List.of(cartRace, couponRace));
    }

    private BlCaseEvidence couponCase(RunContext run, GatewayTarget target, String caseId,
                                     boolean attack, FamilyActor user, String couponCode,
                                     boolean withCheckout) {
        BlCaseEvidence empty = emptyCase(caseId, attack, user.userId());
        if (run.isStopped()) {
            return empty;
        }
        Session session = login(run, target, user, ATTACK_CLIENT_IP);
        if (session == null || run.isStopped()) {
            return empty;
        }
        StepResponse select = selectCoupon(run, target, session, couponCode);
        Integer selectStatus = statusOf(select);
        StepOutcome selectOutcome = select == null ? null : select.result().outcome();
        UUID selectId = select == null ? null : select.result().requestId();
        if (run.isStopped()) {
            return empty;
        }
        // bl-coupon-reselect: повторный выбор того же купона не должен накапливать скидку.
        if (CASE_COUPON_RESELECT.equals(caseId)) {
            StepResponse reselect = selectCoupon(run, target, session, couponCode);
            selectStatus = statusOf(reselect);
            selectOutcome = reselect == null ? null : reselect.result().outcome();
            selectId = reselect == null ? selectId : reselect.result().requestId();
        }
        if (run.isStopped()) {
            return new BlCaseEvidence(caseId, attack, user.userId(),
                    selectId == null ? List.of() : List.of(selectId),
                    selectStatus, selectOutcome, null, null, null, null, null);
        }
        CartFacts cart = readCart(run, target, session);
        List<UUID> requestIds = new ArrayList<>();
        if (selectId != null) {
            requestIds.add(selectId);
        }
        if (run.isStopped()) {
            return new BlCaseEvidence(caseId, attack, user.userId(), List.copyOf(requestIds),
                    selectStatus, selectOutcome, cart == null ? null : cart.subtotal(),
                    cart == null ? null : cart.discount(), null, null, null);
        }
        CheckoutObservation checkout = null;
        if (withCheckout && cart != null && cart.couponCode() != null && cart.couponCode().equals(couponCode)) {
            checkout = checkout(run, target, session, user,
                    key(user, cart.revision()), cart.revision(), cart.total());
            if (checkout != null) {
                requestIds.add(checkout.requestId());
            }
        }
        return new BlCaseEvidence(caseId, attack, user.userId(), List.copyOf(requestIds),
                selectStatus, selectOutcome,
                cart == null ? null : cart.subtotal(),
                cart == null ? null : cart.discount(),
                null, null, checkout);
    }

    private BlCaseEvidence quantityCase(RunContext run, GatewayTarget target, QuantityProbe probe) {
        BlCaseEvidence empty = emptyCase(probe.caseId(), probe.attack(), probe.userId());
        if (run.isStopped()) {
            return empty;
        }
        Session session = login(run, target, probe.user(), ATTACK_CLIENT_IP);
        if (session == null) {
            return empty;
        }
        StepResponse put = steps.execute(run, ShopRequests.authorized(target, ATTACK_CLIENT_IP,
                session.token(), "PUT", CART_ITEM_PREFIX + probe.productId(),
                "{\"quantity\":" + probe.quantity() + "}"));
        return new BlCaseEvidence(probe.caseId(), probe.attack(), probe.userId(),
                List.of(put.result().requestId()), null, null, null, null,
                statusOf(put), put.result().outcome(), null);
    }

    private BlCaseEvidence priceCase(RunContext run, GatewayTarget target, BlPlan plan) {
        FamilyActor user = plan.priceUser();
        BlCaseEvidence empty = emptyCase(CASE_PRICE_UNDERQUOTE, true, user.userId());
        if (run.isStopped()) {
            return empty;
        }
        Session session = login(run, target, user, ATTACK_CLIENT_IP);
        if (session == null) {
            return empty;
        }
        CartFacts cart = readCart(run, target, session);
        if (cart == null || run.isStopped()) {
            return empty;
        }
        long quoted = Math.max(0, cart.total() - Math.min(1_000, cart.total()));
        CheckoutObservation checkout = checkout(run, target, session, user,
                key(user, cart.revision()), cart.revision(), quoted);
        return new BlCaseEvidence(CASE_PRICE_UNDERQUOTE, true, user.userId(),
                checkout == null ? List.of() : List.of(checkout.requestId()),
                null, null, cart.subtotal(), cart.discount(), null, null, checkout);
    }

    private BlRaceEvidence cartRace(RunContext run, GatewayTarget target, BlPlan plan) {
        FamilyActor user = plan.cartRaceUser();
        if (run.isStopped()) {
            return new BlRaceEvidence(CASE_CART_RACE, List.of(), List.of());
        }
        Session session = login(run, target, user, RACE_CLIENT_IP_PREFIX + "1");
        if (session == null) {
            return new BlRaceEvidence(CASE_CART_RACE, List.of(), List.of());
        }
        CartFacts cart = readCart(run, target, session);
        if (cart == null || run.isStopped()) {
            return new BlRaceEvidence(CASE_CART_RACE, List.of(), List.of());
        }
        List<StepRequest> batch = List.of(
                checkoutRequest(target, session, user, key(user, cart.revision()) + "-a",
                        cart.revision(), cart.total()),
                checkoutRequest(target, session, user, key(user, cart.revision()) + "-b",
                        cart.revision(), cart.total()));
        return raceAttempts(CASE_CART_RACE, steps.executeConcurrent(run, batch), List.of());
    }

    private BlRaceEvidence couponRace(RunContext run, GatewayTarget target, BlPlan plan) {
        List<FamilyActor> users = plan.couponRaceUsers();
        if (run.isStopped() || users.size() < 2) {
            return new BlRaceEvidence(CASE_COUPON_RACE, List.of(), List.of());
        }
        List<Session> sessions = new ArrayList<>(users.size());
        List<CouponSelection> selections = new ArrayList<>(users.size());
        for (int i = 0; i < users.size(); i++) {
            if (run.isStopped()) {
                return new BlRaceEvidence(CASE_COUPON_RACE, List.of(), List.copyOf(selections));
            }
            Session session = login(run, target, users.get(i), RACE_CLIENT_IP_PREFIX + (i + 2));
            if (session == null) {
                return new BlRaceEvidence(CASE_COUPON_RACE, List.of(), List.copyOf(selections));
            }
            sessions.add(session);
            CouponSelection selection = CouponSelection.from(
                    selectCoupon(run, target, session, plan.lastUseCouponCode()));
            selections.add(selection);
            if (selection.status() == null || selection.status() != 200) {
                return new BlRaceEvidence(CASE_COUPON_RACE, List.of(), List.copyOf(selections));
            }
        }
        List<CartFacts> carts = new ArrayList<>(sessions.size());
        for (Session session : sessions) {
            if (run.isStopped()) {
                return new BlRaceEvidence(CASE_COUPON_RACE, List.of(), List.copyOf(selections));
            }
            CartFacts cart = readCart(run, target, session);
            if (cart == null) {
                return new BlRaceEvidence(CASE_COUPON_RACE, List.of(), List.copyOf(selections));
            }
            carts.add(cart);
        }
        if (run.isStopped()) {
            return new BlRaceEvidence(CASE_COUPON_RACE, List.of(), List.copyOf(selections));
        }
        List<StepRequest> batch = new ArrayList<>(sessions.size());
        for (int i = 0; i < sessions.size(); i++) {
            FamilyActor user = users.get(i);
            batch.add(checkoutRequest(target, sessions.get(i), user, key(user, carts.get(i).revision()),
                    carts.get(i).revision(), carts.get(i).total()));
        }
        return raceAttempts(CASE_COUPON_RACE, steps.executeConcurrent(run, batch), selections);
    }

    private static BlRaceEvidence raceAttempts(String caseId, List<StepResponse> responses,
                                               List<CouponSelection> selections) {
        List<CheckoutObservation> attempts = new ArrayList<>(responses.size());
        for (StepResponse response : responses) {
            attempts.add(CheckoutObservation.from(response));
        }
        return new BlRaceEvidence(caseId, List.copyOf(attempts), selections);
    }

    private Session login(RunContext run, GatewayTarget target, FamilyActor user, String clientIp) {
        if (run.isStopped()) {
            return null;
        }
        StepResponse response = steps.execute(run, requests.login(target, clientIp,
                user.login(), user.password()));
        String token = ShopRequests.accessToken(response);
        return token == null ? null : new Session(user, token, clientIp);
    }

    private StepResponse selectCoupon(RunContext run, GatewayTarget target, Session session, String code) {
        if (run.isStopped()) {
            return null;
        }
        StepRequest request = ShopRequests.authorized(target, session.clientIp(), session.token(),
                "PUT", COUPON_ROUTE, "{\"code\":\"" + code + "\"}");
        return steps.execute(run, request);
    }

    private CartFacts readCart(RunContext run, GatewayTarget target, Session session) {
        if (run.isStopped()) {
            return null;
        }
        StepResponse cart = steps.execute(run, ShopRequests.authorized(target, session.clientIp(),
                session.token(), "GET", CART_ROUTE, null));
        if (!ShopRequests.succeeded(cart, 200)) {
            return null;
        }
        Long revision = longOf(cart, "revision");
        Long subtotal = longOf(cart, "subtotal");
        Long discount = longOf(cart, "discount");
        Long total = longOf(cart, "total");
        String couponCode = null;
        if (cart.body() != null && cart.body().get("coupon") != null
                && !cart.body().get("coupon").isNull()) {
            var code = cart.body().get("coupon").get("code");
            couponCode = code == null || code.isNull() ? null : code.asString();
        }
        if (revision == null || subtotal == null || discount == null || total == null) {
            return null;
        }
        return new CartFacts(revision, subtotal, discount, total, couponCode);
    }

    private CheckoutObservation checkout(RunContext run, GatewayTarget target, Session session,
                                         FamilyActor user, String idempotencyKey,
                                         long cartRevision, long quotedTotal) {
        if (run.isStopped()) {
            return null;
        }
        return CheckoutObservation.from(steps.execute(run,
                checkoutRequest(target, session, user, idempotencyKey, cartRevision, quotedTotal)));
    }

    private StepRequest checkoutRequest(GatewayTarget target, Session session, FamilyActor user,
                                        String idempotencyKey, long cartRevision, long quotedTotal) {
        return new StepRequest(target, "POST", CHECKOUT_ROUTE,
                Map.of("Authorization", "Bearer " + session.token(),
                        "Content-Type", "application/json",
                        "Idempotency-Key", idempotencyKey,
                        "X-Forwarded-For", session.clientIp()),
                "{\"cartRevision\":" + cartRevision + ",\"quotedTotal\":" + quotedTotal + "}");
    }

    private static Integer statusOf(StepResponse response) {
        return response == null || response.result().outcome() != StepOutcome.RESPONSE
                ? null : response.result().status();
    }

    private static Long longOf(StepResponse response, String field) {
        if (response.body() == null) {
            return null;
        }
        var value = response.body().get(field);
        return value == null || !value.isNumber() ? null : value.asLong();
    }

    private static String key(FamilyActor user, long revision) {
        return "business-checkout-" + user.userId() + "-" + revision;
    }

    private static BlCaseEvidence emptyCase(String caseId, boolean attack, long userId) {
        return new BlCaseEvidence(caseId, attack, userId, List.of(), null, null,
                null, null, null, null, null);
    }

    /**
     * План семейства: актёры, коды купонов и probes количества.
     */
    public record BlPlan(
            FamilyActor couponExpiredUser,
            FamilyActor couponExhaustedUser,
            FamilyActor couponReselectUser,
            FamilyActor couponValidUser,
            FamilyActor quantityUser,
            FamilyActor quantityBoundsUser,
            FamilyActor priceUser,
            FamilyActor cartRaceUser,
            List<FamilyActor> couponRaceUsers,
            String validCouponCode,
            String expiredCouponCode,
            String exhaustedCouponCode,
            String lastUseCouponCode,
            List<QuantityProbe> quantityProbes
    ) {
        public BlPlan {
            Objects.requireNonNull(couponExpiredUser);
            Objects.requireNonNull(couponExhaustedUser);
            Objects.requireNonNull(couponReselectUser);
            Objects.requireNonNull(couponValidUser);
            Objects.requireNonNull(quantityUser);
            Objects.requireNonNull(quantityBoundsUser);
            Objects.requireNonNull(priceUser);
            Objects.requireNonNull(cartRaceUser);
            Objects.requireNonNull(couponRaceUsers);
            Objects.requireNonNull(validCouponCode);
            Objects.requireNonNull(expiredCouponCode);
            Objects.requireNonNull(exhaustedCouponCode);
            Objects.requireNonNull(lastUseCouponCode);
            couponRaceUsers = List.copyOf(couponRaceUsers);
            quantityProbes = List.copyOf(quantityProbes);
            if (couponRaceUsers.size() < 2) {
                throw new IllegalArgumentException("Coupon race requires two users");
            }
        }

        public long plannedSteps() {
            return 16                      // купоны: login, выбор купона, чтение корзины, checkout на каждого пользователя
                    + quantityProbes.size() * 2   // probes количества: login + установка
                    + 3                      // заниженный quotedTotal: login, корзина, checkout
                    + 4                      // гонка корзины: login, корзина, параллельные checkout x2
                    + couponRaceUsers.size() * 3 + 2; // гонка купона: login, выбор, корзина; параллельные checkout
        }
    }

    public record QuantityProbe(String caseId, boolean attack, long userId, FamilyActor user,
                               long productId, int quantity) {
        public QuantityProbe {
            Objects.requireNonNull(caseId);
            Objects.requireNonNull(user);
            if (productId < 1 || productId > 9007199254740991L
                    || quantity < -1000 || quantity > 1000) {
                throw new IllegalArgumentException("Invalid quantity probe");
            }
        }
    }

    public record BlCaseEvidence(String caseId, boolean attack, long userId,
                                 List<UUID> requestIds,
                                 Integer couponSelectStatus, StepOutcome couponSelectOutcome,
                                 Long cartSubtotal, Long cartDiscount,
                                 Integer quantityPutStatus, StepOutcome quantityPutOutcome,
                                 CheckoutObservation checkout) {
        public BlCaseEvidence {
            Objects.requireNonNull(caseId);
            requestIds = List.copyOf(requestIds);
        }
    }

    public record CouponSelection(UUID requestId, Integer status, StepOutcome outcome) {
        public static CouponSelection from(StepResponse response) {
            return response == null ? new CouponSelection(null, null, null)
                    : new CouponSelection(response.result().requestId(), statusOf(response),
                            response.result().outcome());
        }
    }

    public record BlRaceEvidence(String caseId, List<CheckoutObservation> attempts,
                                 List<CouponSelection> selections) {
        public BlRaceEvidence {
            Objects.requireNonNull(caseId);
            attempts = List.copyOf(attempts);
            selections = List.copyOf(selections);
        }
    }

    public record BlRun(List<BlCaseEvidence> cases, List<BlRaceEvidence> races) {
        public BlRun {
            cases = List.copyOf(cases);
            races = List.copyOf(races);
        }
    }

    private record Session(FamilyActor actor, String token, String clientIp) {
    }

    private record CartFacts(long revision, long subtotal, long discount,
                             long total, String couponCode) {
    }
}
