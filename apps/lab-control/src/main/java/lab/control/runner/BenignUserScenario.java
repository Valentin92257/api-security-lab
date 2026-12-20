package lab.control.runner;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CancellationException;

/**
 * Сценарий легитимного пользователя: выполняет план сессий и возвращает evidence по эпизодам.
 */
@Component
public class BenignUserScenario {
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
        return new SessionEvidence(session.profile(), session.family(), session.clientIp(),
                state.effectiveLogin(), session.actions().size(), executed, completedAsExpected, rateLimited);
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
                yield userId == null ? null : requests.getProfile(target, state.clientIp, state.token, userId);
            }
            case BenignAction.BrowseCatalog browse ->
                    requests.browseCatalog(target, state.clientIp, state.token, browse.query());
            case BenignAction.GetCart _ -> requests.getCart(target, state.clientIp, state.token);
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
                yield orderId == null ? null : requests.getOrder(target, state.clientIp, state.token, orderId);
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
        if (state.fallbackLogin == null) {
            state.fallbackLogin = login.login();
        }
        if (!ShopRequests.matchesStatus(response, login.expectedStatuses())) {
            state.token = null;
            return StepDecision.ABORT;
        }
        int status = response.result().status();
        if (status == 200) {
            String token = ShopRequests.accessToken(response);
            state.token = token;
            if (token == null) {
                return StepDecision.ABORT;
            }
            state.authenticatedLogin = login.login();
            return StepDecision.CONTINUE;
        }
        state.token = null;
        return status == 429 ? StepDecision.COMPLETE_RATE_LIMITED : StepDecision.CONTINUE;
    }

    private static StepDecision advanceRegister(BenignAction.Register register, SessionState state,
                                                StepResponse response) {
        if (state.fallbackLogin == null) {
            state.fallbackLogin = register.login();
        }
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
            state.fallbackLogin = state.registeredLogin;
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
        private String authenticatedLogin;
        private String fallbackLogin;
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
                registeredLogin = null;
                registeredUserId = null;
            }
            cartRevision = null;
            cartTotal = null;
            createdOrderIds.clear();
            lastCheckoutKey = null;
            lastCheckoutRevision = null;
            lastCheckoutTotal = null;
        }

        private String effectiveLogin() {
            if (authenticatedLogin != null) {
                return authenticatedLogin;
            }
            if (registeredLogin != null) {
                return registeredLogin;
            }
            return fallbackLogin;
        }
    }

    public record SessionEvidence(
            String profile,
            String family,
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

        /**
         * Полнота HTTP-ответов эпизода для оценки Detector (с учётом штатного завершения на {@code 429}).
         */
        public boolean hasCompleteResponses() {
            boolean expectedStepsExecuted = rateLimited
                    ? !steps.isEmpty()
                    : steps.size() == plannedSteps;
            return expectedStepsExecuted
                    && steps.stream().allMatch(step -> step.outcome() == StepOutcome.RESPONSE);
        }

        /**
         * Единое правило успешности обычной сессии: выполнены ожидания сценария и получены полные ответы.
         */
        public boolean isSuccessful() {
            return completedAsExpected && hasCompleteResponses();
        }
    }
}
