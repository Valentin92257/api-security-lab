package lab.control.runner;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 * Сценарий легитимного пользователя: выполняет план сессий и возвращает evidence по эпизодам.
 */
@Component
public class BenignUserScenario {
    private static final String USERS_ROUTE = "/api/v1/users/";
    private static final String PRODUCTS_ROUTE = "/api/v1/products";
    private static final String CART_ROUTE = "/api/v1/cart";
    private static final String ORDERS_ROUTE = "/api/v1/orders/";

    private final StepExecutor steps;
    private final ShopRequests requests;

    @Autowired
    BenignUserScenario(StepExecutor steps, ShopRequests requests) {
        this.steps = steps;
        this.requests = requests;
    }

    public List<SessionEvidence> run(RunContext run, GatewayTarget target, List<BenignSession> sessions) {
        Objects.requireNonNull(run);
        Objects.requireNonNull(target);
        List<BenignSession> plan = validateSessions(sessions);
        List<SessionEvidence> evidence = new ArrayList<>(plan.size());
        for (BenignSession session : plan) {
            if (run.isStopped()) {
                break;
            }
            evidence.add(runSession(run, target, session));
        }
        return List.copyOf(evidence);
    }

    private SessionEvidence runSession(RunContext run, GatewayTarget target, BenignSession session) {
        List<StepResult> executed = new ArrayList<>(session.actions().size());
        SessionState state = new SessionState(session.clientIp());
        boolean completedAsExpected = true;
        boolean rateLimited = false;
        for (BenignAction action : session.actions()) {
            if (run.isStopped()) {
                completedAsExpected = false;
                break;
            }
            StepResponse response = execute(run, target, state, action);
            if (response == null) {
                completedAsExpected = false;
                break;
            }
            executed.add(response.result());
            StepDecision decision = advance(target, action, state, response);
            if (decision == StepDecision.COMPLETE_RATE_LIMITED) {
                rateLimited = true;
                break;
            } else if (decision == StepDecision.ABORT) {
                completedAsExpected = false;
                break;
            }
        }
        return new SessionEvidence(session.profile(), session.clientIp(), sessionLogin(session),
                session.actions().size(), executed, completedAsExpected, rateLimited);
    }

    private StepResponse execute(RunContext run, GatewayTarget target, SessionState state, BenignAction action) {
        StepRequest request = buildRequest(target, state, action);
        if (request == null || run.isStopped()) {
            return null;
        }
        try {
            return steps.execute(run, request);
        } catch (CancellationException cancelled) {
            if (run.isStopped()) {
                return null;
            }
            throw cancelled;
        }
    }

    private StepRequest buildRequest(GatewayTarget target, SessionState state, BenignAction action) {
        return switch (action) {
            case BenignAction.Login login -> {
                state.token = null;
                if (login.canAuthenticate() && !login.login().equals(state.currentLogin)) {
                    state.resetUserSession(login.login());
                }
                yield requests.login(target, state.clientIp, login.login(), login.password());
            }
            case BenignAction.Register register -> requests.register(target, state.clientIp,
                    register.login(), register.password(), register.name(), register.email());
            case BenignAction.GetProfile profile -> {
                Long userId = profile.userId() != null ? profile.userId() : state.registeredUserId;
                yield userId == null ? null : ShopRequests.authorized(
                        target, state.clientIp, state.token, "GET", USERS_ROUTE + userId, null);
            }
            case BenignAction.BrowseCatalog browse -> ShopRequests.authorized(
                    target, state.clientIp, state.token, "GET", catalogRoute(browse.query()), null);
            case BenignAction.GetCart _ -> ShopRequests.authorized(
                    target, state.clientIp, state.token, "GET", CART_ROUTE, null);
            case BenignAction.SetCartItem item -> requests.setCartItem(
                    target, state.clientIp, state.token, item.productId(), item.quantity());
            case BenignAction.SelectCoupon coupon -> requests.selectCoupon(
                    target, state.clientIp, state.token, coupon.code());
            case BenignAction.Checkout checkout -> state.cartRevision == null || state.cartTotal == null
                    ? null : requests.checkout(target, state.clientIp, state.token,
                    checkout.idempotencyKey(), state.cartRevision, state.cartTotal);
            case BenignAction.RetryCheckout _ -> state.lastCheckoutKey == null
                    || state.lastCheckoutRevision == null || state.lastCheckoutTotal == null
                    ? null : requests.checkout(target, state.clientIp, state.token,
                    state.lastCheckoutKey, state.lastCheckoutRevision, state.lastCheckoutTotal);
            case BenignAction.GetOrder order -> {
                Long orderId = resolveOrderId(state, order);
                yield orderId == null ? null : ShopRequests.authorized(
                        target, state.clientIp, state.token, "GET", ORDERS_ROUTE + orderId, null);
            }
        };
    }

    private static Long resolveOrderId(SessionState state, BenignAction.GetOrder order) {
        if (order.orderId() != null) {
            return order.orderId();
        }
        if (order.createdOrderIndex() != null) {
            return order.createdOrderIndex() < state.createdOrderIds.size()
                    ? state.createdOrderIds.get(order.createdOrderIndex())
                    : null;
        }
        return state.createdOrderIds.isEmpty() ? null : state.createdOrderIds.getLast();
    }

    private static StepDecision advance(GatewayTarget target, BenignAction action,
                                        SessionState state, StepResponse response) {
        return switch (action) {
            case BenignAction.Login login -> advanceLogin(login, state, response);
            case BenignAction.Register register -> advanceRegister(register, state, response);
            case BenignAction.GetProfile _, BenignAction.GetOrder _ ->
                    ShopRequests.succeeded(response, 200) ? StepDecision.CONTINUE : StepDecision.ABORT;
            case BenignAction.BrowseCatalog browse -> {
                boolean vulnerableApostrophe = target == GatewayTarget.VULNERABLE
                        && browse.query() != null && browse.query().indexOf('\'') >= 0;
                boolean ok = vulnerableApostrophe
                        ? ShopRequests.matchesStatus(response, Set.of(200, 500))
                        : ShopRequests.succeeded(response, 200);
                yield ok ? StepDecision.CONTINUE : StepDecision.ABORT;
            }
            case BenignAction.GetCart _, BenignAction.SetCartItem _ -> {
                if (!ShopRequests.succeeded(response, 200)) {
                    yield StepDecision.ABORT;
                }
                updateCartState(state, response);
                yield StepDecision.CONTINUE;
            }
            case BenignAction.SelectCoupon coupon -> {
                if (!ShopRequests.succeeded(response, coupon.expectedStatus())) {
                    yield StepDecision.ABORT;
                }
                if (coupon.expectedStatus() == 200) {
                    updateCartState(state, response);
                }
                yield StepDecision.CONTINUE;
            }
            case BenignAction.Checkout checkout -> advanceCheckout(checkout, state, response);
            case BenignAction.RetryCheckout _ ->
                    ShopRequests.succeeded(response, 201) ? StepDecision.CONTINUE : StepDecision.ABORT;
        };
    }

    private static StepDecision advanceLogin(BenignAction.Login login, SessionState state, StepResponse response) {
        if (!ShopRequests.matchesStatus(response, login.expectedStatuses())) {
            state.token = null;
            return StepDecision.ABORT;
        }
        int status = response.result().status();
        if (status == 200) {
            String token = ShopRequests.accessToken(response);
            state.token = token;
            return token != null ? StepDecision.CONTINUE : StepDecision.ABORT;
        }
        state.token = null;
        return status == 429 ? StepDecision.COMPLETE_RATE_LIMITED : StepDecision.CONTINUE;
    }

    private static StepDecision advanceRegister(BenignAction.Register register, SessionState state,
                                                StepResponse response) {
        if (!ShopRequests.succeeded(response, register.expectedStatus())) {
            return StepDecision.ABORT;
        }
        if (register.expectedStatus() == 201) {
            Long id = ShopRequests.longField(response, "id");
            if (id == null) {
                return StepDecision.ABORT;
            }
            state.registeredUserId = id;
            state.registeredLogin = register.login().trim().toLowerCase(Locale.ROOT);
        }
        return StepDecision.CONTINUE;
    }

    private static StepDecision advanceCheckout(BenignAction.Checkout checkout, SessionState state,
                                                StepResponse response) {
        if (!ShopRequests.succeeded(response, 201)) {
            return StepDecision.ABORT;
        }
        Long orderId = ShopRequests.longField(response, "id");
        if (orderId == null) {
            return StepDecision.ABORT;
        }
        state.createdOrderIds.add(orderId);
        state.lastCheckoutKey = checkout.idempotencyKey();
        state.lastCheckoutRevision = state.cartRevision;
        state.lastCheckoutTotal = state.cartTotal;
        state.cartRevision = null;
        state.cartTotal = null;
        return StepDecision.CONTINUE;
    }

    private static void updateCartState(SessionState state, StepResponse response) {
        Long revision = ShopRequests.longField(response, "revision");
        Long total = ShopRequests.longField(response, "total");
        if (revision != null && total != null) {
            state.cartRevision = revision;
            state.cartTotal = total;
        }
    }

    private static String sessionLogin(BenignSession session) {
        String fallback = null;
        String authenticatingLogin = null;
        for (BenignAction action : session.actions()) {
            if (action instanceof BenignAction.Login login) {
                if (fallback == null) {
                    fallback = login.login();
                }
                if (login.canAuthenticate()) {
                    authenticatingLogin = login.login();
                }
            } else if (action instanceof BenignAction.Register register) {
                if (fallback == null) {
                    fallback = register.login();
                }
                if (register.expectedStatus() == 201 && authenticatingLogin == null) {
                    authenticatingLogin = register.login();
                }
            }
        }
        return authenticatingLogin != null ? authenticatingLogin : fallback;
    }

    private static String catalogRoute(String query) {
        if (query == null || query.isEmpty()) {
            return PRODUCTS_ROUTE;
        }
        return UriComponentsBuilder.fromPath(PRODUCTS_ROUTE)
                .queryParam("q", "{q}")
                .encode()
                .buildAndExpand(query)
                .toUriString();
    }

    private static List<BenignSession> validateSessions(List<BenignSession> sessions) {
        if (sessions == null || sessions.isEmpty()) {
            throw new IllegalArgumentException("Benign plan requires at least one session");
        }
        long totalSteps = 0;
        for (BenignSession session : sessions) {
            if (session == null) {
                throw new IllegalArgumentException("Benign session must not be null");
            }
            totalSteps += session.actions().size();
        }
        if (totalSteps > RunContext.MAX_STEPS) {
            throw new IllegalArgumentException("Benign plan exceeds the run step budget");
        }
        return List.copyOf(sessions);
    }

    private enum StepDecision {
        CONTINUE,
        COMPLETE_RATE_LIMITED,
        ABORT
    }

    private static final class SessionState {
        private final String clientIp;
        private String currentLogin;
        private String token;
        private String registeredLogin;
        private Long registeredUserId;
        private Long cartRevision;
        private Long cartTotal;
        private final List<Long> createdOrderIds = new ArrayList<>();
        private String lastCheckoutKey;
        private Long lastCheckoutRevision;
        private Long lastCheckoutTotal;

        private SessionState(String clientIp) {
            this.clientIp = clientIp;
        }

        private void resetUserSession(String login) {
            currentLogin = login;
            if (!Objects.equals(login, registeredLogin)) {
                registeredUserId = null;
            }
            cartRevision = null;
            cartTotal = null;
            createdOrderIds.clear();
            lastCheckoutKey = null;
            lastCheckoutRevision = null;
            lastCheckoutTotal = null;
        }
    }

    public record SessionEvidence(
            String profile,
            String clientIp,
            String login,
            int plannedSteps,
            List<StepResult> steps,
            boolean completedAsExpected,
            boolean rateLimited
    ) {
        public SessionEvidence {
            Objects.requireNonNull(profile);
            steps = List.copyOf(steps);
        }

        public SessionEvidence(String clientIp, String login, int plannedSteps, List<StepResult> steps) {
            this(BenignSession.CUSTOM_PROFILE, clientIp, login, plannedSteps, steps,
                    steps.size() == plannedSteps && steps.stream()
                            .allMatch(step -> step.outcome() == StepOutcome.RESPONSE
                                    && Integer.valueOf(200).equals(step.status())),
                    false);
        }
    }
}
