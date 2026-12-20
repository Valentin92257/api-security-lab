package lab.control.runner;

import lab.contracts.json.ContractJsonCodec;
import lab.contracts.json.ContractValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BenignUserScenarioTest {
    private final HttpClient client = mock(HttpClient.class);
    private final List<StepResult> saved = new ArrayList<>();
    private final StepResultSink sink = mock(StepResultSink.class, invocation -> {
        if (invocation.getMethod().getName().equals("save")) {
            saved.add(invocation.getArgument(0));
        }
        return null;
    });
    private final ShopContractValidator validator = mock(ShopContractValidator.class);
    private final ContractJsonCodec json = new ContractJsonCodec();
    private final StepExecutor executor = new StepExecutor(client, sink, validator);
    private final BenignUserScenario scenario = new BenignUserScenario(executor, new ShopRequests(validator, json));
    private final UUID trialId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();

    @ParameterizedTest
    @EnumSource(GatewayTarget.class)
    void executesShopperV0FlowThroughSelectedGateway(GatewayTarget target) {
        respondAllOk("benign-jwt-1");
        var session = BenignSession.shopper(
                "198.51.100.10", "cs_benign_01", "password-secret", "Keyboard", 4L, 2);

        var evidence = run(target, List.of(session));

        String expectedHost = target == GatewayTarget.VULNERABLE ? "http://lab-gateway:8081" : "http://lab-gateway:8082";
        var sent = capturedRequests(3);
        assertThat(evidence).singleElement().satisfies(entry -> {
            assertThat(entry.profile()).isEqualTo("shopper");
            assertThat(entry.clientIp()).isEqualTo("198.51.100.10");
            assertThat(entry.login()).isEqualTo("cs_benign_01");
            assertThat(entry.plannedSteps()).isEqualTo(3);
            assertThat(entry.steps()).containsExactlyElementsOf(saved);
            assertThat(entry.completedAsExpected()).isTrue();
            assertThat(entry.rateLimited()).isFalse();
        });
        assertThat(saved).hasSize(3).allSatisfy(result -> {
            assertThat(result.trialId()).isEqualTo(trialId);
            assertThat(result.runId()).isEqualTo(runId);
            assertThat(result.target()).isEqualTo(target);
            assertThat(result.outcome()).isEqualTo(StepOutcome.RESPONSE);
            assertThat(result.status()).isEqualTo(200);
        });

        HttpRequest login = sent.get(0);
        assertThat(login.method()).isEqualTo("POST");
        assertThat(login.uri().toString()).isEqualTo(expectedHost + "/api/v1/auth/login");
        assertThat(login.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(login.headers().firstValue("X-Forwarded-For")).contains("198.51.100.10");
        assertThat(login.headers().firstValue("Authorization")).isEmpty();
        assertThat(login.headers().firstValue("X-Request-Id")).contains(saved.get(0).requestId().toString());
        JsonNode loginBody = json.jsonMapper().readTree(bodyOf(login));
        assertThat(loginBody.get("login").asString()).isEqualTo("cs_benign_01");
        assertThat(loginBody.get("password").asString()).isEqualTo("password-secret");

        HttpRequest products = sent.get(1);
        assertThat(products.method()).isEqualTo("GET");
        assertThat(products.uri().toString()).isEqualTo(expectedHost + "/api/v1/products?q=Keyboard");
        assertThat(products.headers().firstValue("Authorization")).contains("Bearer benign-jwt-1");
        assertThat(products.headers().firstValue("X-Forwarded-For")).contains("198.51.100.10");
        assertThat(products.headers().firstValue("Content-Type")).isEmpty();
        assertThat(products.headers().firstValue("X-Request-Id")).contains(saved.get(1).requestId().toString());
        assertThat(saved.get(1).route()).isEqualTo("/api/v1/products");

        HttpRequest cart = sent.get(2);
        assertThat(cart.method()).isEqualTo("PUT");
        assertThat(cart.uri().toString()).isEqualTo(expectedHost + "/api/v1/cart/items/4");
        assertThat(cart.headers().firstValue("Authorization")).contains("Bearer benign-jwt-1");
        assertThat(cart.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(cart.headers().firstValue("X-Forwarded-For")).contains("198.51.100.10");
        assertThat(cart.headers().firstValue("X-Request-Id")).contains(saved.get(2).requestId().toString());
        assertThat(bodyOf(cart)).isEqualTo("{\"quantity\":2}");

        verify(validator, times(1)).validateLoginRequest(anyString());
        String evidenceJson = json.jsonMapper().writeValueAsString(evidence);
        assertThat(evidence.toString()).doesNotContain("password-secret", "benign-jwt-1");
        assertThat(evidenceJson).doesNotContain("password-secret", "benign-jwt-1", "password", "accessToken");
        assertThat(saved.toString()).doesNotContain("password-secret", "benign-jwt-1");
    }

    @Test
    void encodesCatalogQueryCharactersAndOmitsEmptyQuery() {
        respondAllOk("benign-jwt");
        var session = new BenignSession("198.51.100.12", List.of(
                new BenignAction.Login("cs_benign_01", "password-secret"),
                new BenignAction.BrowseCatalog("developer's 50% _calibrated & +"),
                new BenignAction.BrowseCatalog(null),
                new BenignAction.BrowseCatalog("")));

        run(GatewayTarget.PROTECTED, List.of(session));

        var sent = capturedRequests(4);
        assertThat(sent.get(1).uri().getRawQuery()).isEqualTo("q=developer%27s%2050%25%20_calibrated%20%26%20%2B");
        assertThat(sent.get(2).uri().getRawQuery()).isNull();
        assertThat(sent.get(3).uri().getRawQuery()).isNull();
        assertThat(saved.subList(1, 4)).allSatisfy(result -> assertThat(result.route()).isEqualTo("/api/v1/products"));
    }

    @Test
    void isolatesTokensAndClientAddressesAcrossMultipleSessions() {
        var loginCounter = new AtomicInteger();
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(_ -> CompletableFuture.completedFuture(httpResponse(200)));
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            if (route == ShopRoute.LOGIN) {
                return tokenBody("token-session-" + loginCounter.incrementAndGet());
            }
            return json.jsonMapper().createObjectNode();
        });
        var first = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-one", "Mouse", 1L, 1);
        var second = BenignSession.shopper("198.51.100.11", "bola_benign_01", "password-two", null, 2L, 3);

        var evidence = run(GatewayTarget.VULNERABLE, List.of(first, second));

        assertThat(evidence).hasSize(2);
        assertThat(evidence.get(0).clientIp()).isEqualTo("198.51.100.10");
        assertThat(evidence.get(0).login()).isEqualTo("cs_benign_01");
        assertThat(evidence.get(0).plannedSteps()).isEqualTo(3);
        assertThat(evidence.get(0).steps()).hasSize(3);
        assertThat(evidence.get(1).clientIp()).isEqualTo("198.51.100.11");
        assertThat(evidence.get(1).login()).isEqualTo("bola_benign_01");
        assertThat(evidence.get(1).plannedSteps()).isEqualTo(3);
        assertThat(evidence.get(1).steps()).hasSize(3);

        var sent = capturedRequests(6);
        assertThat(sent.subList(0, 3)).allSatisfy(req ->
                assertThat(req.headers().firstValue("X-Forwarded-For")).contains("198.51.100.10"));
        assertThat(sent.subList(1, 3)).allSatisfy(req ->
                assertThat(req.headers().firstValue("Authorization")).contains("Bearer token-session-1"));
        assertThat(sent.subList(3, 6)).allSatisfy(req ->
                assertThat(req.headers().firstValue("X-Forwarded-For")).contains("198.51.100.11"));
        assertThat(sent.subList(4, 6)).allSatisfy(req ->
                assertThat(req.headers().firstValue("Authorization")).contains("Bearer token-session-2"));
    }

    @Test
    void abortsOnlyTheFailedSessionWhenLoginIsRejectedAndContinuesNext() {
        var loginAttempts = new AtomicInteger();
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(call -> {
            HttpRequest req = call.getArgument(0);
            if (req.uri().getRawPath().equals("/api/v1/auth/login") && loginAttempts.incrementAndGet() == 1) {
                return CompletableFuture.completedFuture(httpResponse(401));
            }
            return CompletableFuture.completedFuture(httpResponse(200));
        });
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            int status = call.getArgument(1);
            return route == ShopRoute.LOGIN && status == 200 ? tokenBody("second-jwt") : json.jsonMapper().createObjectNode();
        });
        var first = BenignSession.shopper("198.51.100.10", "cs_benign_01", "wrong-pass1", null, 1L, 1);
        var second = BenignSession.shopper("198.51.100.11", "bola_benign_01", "password-two", "Lamp", 2L, 1);

        var evidence = run(GatewayTarget.PROTECTED, List.of(first, second));

        assertThat(evidence).hasSize(2);
        assertThat(evidence.get(0).steps()).singleElement()
                .satisfies(step -> assertThat(step.status()).isEqualTo(401));
        assertThat(evidence.get(1).steps()).hasSize(3);
        capturedRequests(4);
    }

    @Test
    void stopsSessionWhenCatalogStepFailsOrLoginHasNoValidatedBody() {
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(call -> {
            HttpRequest req = call.getArgument(0);
            int status = req.uri().getRawPath().equals("/api/v1/products") ? 500 : 200;
            return CompletableFuture.completedFuture(httpResponse(status));
        });
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            return route == ShopRoute.LOGIN ? tokenBody("jwt-1") : json.jsonMapper().createObjectNode();
        });
        var catalogFails = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-one", "Desk", 1L, 1);

        var evidence = run(GatewayTarget.VULNERABLE, List.of(catalogFails));

        assertThat(evidence).singleElement().satisfies(entry -> assertThat(entry.steps()).hasSize(2));
        capturedRequests(2);

        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenReturn(null);
        var noBodyLogin = BenignSession.shopper("198.51.100.11", "cs_benign_01", "password-one", null, 1L, 1);

        var secondEvidence = run(GatewayTarget.VULNERABLE, List.of(noBodyLogin));

        assertThat(secondEvidence).singleElement().satisfies(entry -> assertThat(entry.steps()).hasSize(1));
    }

    @Test
    void validatesLoginRequestBeforeSending() {
        doThrow(new ContractValidationException("Request rejected"))
                .when(validator).validateLoginRequest(anyString());
        var session = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-secret", null, 1L, 1);

        assertThatThrownBy(() -> run(GatewayTarget.PROTECTED, List.of(session)))
                .isInstanceOf(ContractValidationException.class);

        verifyNoInteractions(client, sink);
    }

    @Test
    void rejectsEmptyNullOrOverBudgetPlansBeforeSending() {
        var session = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-secret", null, 1L, 1);
        List<BenignSession> withNull = new ArrayList<>();
        withNull.add(session);
        withNull.add(null);
        List<BenignSession> overBudget = new ArrayList<>();
        for (int i = 0; i < 134; i++) {
            overBudget.add(session);
        }

        assertThatThrownBy(() -> run(GatewayTarget.PROTECTED, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> run(GatewayTarget.PROTECTED, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> run(GatewayTarget.PROTECTED, withNull))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> run(GatewayTarget.PROTECTED, overBudget))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(client, sink, validator);
    }

    @Test
    void acceptsPlanAtTheExactStepBudget() {
        respondAllOk("budget-jwt");
        List<BenignAction> actions = new ArrayList<>(RunContext.MAX_STEPS);
        actions.add(new BenignAction.Login("cs_benign_01", "password-secret"));
        for (int i = 1; i < RunContext.MAX_STEPS; i++) {
            actions.add(new BenignAction.BrowseCatalog(null));
        }

        var evidence = run(GatewayTarget.PROTECTED, List.of(new BenignSession("198.51.100.10", actions)));

        assertThat(evidence).singleElement().satisfies(entry ->
                assertThat(entry.steps()).hasSize(RunContext.MAX_STEPS));
        capturedRequests(RunContext.MAX_STEPS);
    }

    @Test
    void stopsWhenInterruptedBeforeOrDuringValidationOrExecution() {
        var session = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-secret", null, 1L, 1);
        try {
            Thread.currentThread().interrupt();
            assertThat(run(GatewayTarget.PROTECTED, List.of(session))).isEmpty();
            verifyNoInteractions(client, sink, validator);
        } finally {
            Thread.interrupted();
        }

        doAnswer(_ -> {
            Thread.currentThread().interrupt();
            return null;
        }).when(validator).validateLoginRequest(anyString());
        try {
            var evidence = run(GatewayTarget.PROTECTED, List.of(session));
            assertThat(evidence).singleElement().satisfies(entry -> assertThat(entry.steps()).isEmpty());
            verifyNoInteractions(client, sink);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void stopsRunAfterAnInterruptedHttpStep() {
        var pending = new CompletableFuture<HttpResponse<byte[]>>();
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(_ -> {
            Thread.currentThread().interrupt();
            return pending;
        });
        var first = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-one", null, 1L, 1);
        var second = BenignSession.shopper("198.51.100.11", "bola_benign_01", "password-two", null, 2L, 1);

        try {
            var evidence = run(GatewayTarget.PROTECTED, List.of(first, second));
            assertThat(evidence).singleElement().satisfies(entry ->
                    assertThat(entry.steps()).singleElement().satisfies(step ->
                            assertThat(step.outcome()).isEqualTo(StepOutcome.INTERRUPTED)));
            capturedRequests(1);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void executesAllOperationsWithExpectedErrorsRetriesAndSequentialOrders() {
        var registerCalls = new AtomicInteger();
        var loginCalls = new AtomicInteger();
        var couponCalls = new AtomicInteger();
        var checkoutCalls = new AtomicInteger();
        var readOrderId = new AtomicLong(101L);
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(call -> {
            HttpRequest req = call.getArgument(0);
            String path = req.uri().getRawPath();
            int status = switch (path) {
                case "/api/v1/auth/register" -> registerCalls.incrementAndGet() == 1 ? 400 : 201;
                case "/api/v1/auth/login" -> switch (loginCalls.incrementAndGet()) {
                    case 1 -> 400;
                    case 2 -> 401;
                    default -> 200;
                };
                case "/api/v1/cart/coupon" -> couponCalls.incrementAndGet() == 1 ? 404 : 200;
                case "/api/v1/orders" -> 201;
                default -> {
                    if (path.startsWith("/api/v1/orders/")) {
                        readOrderId.set(Long.parseLong(path.substring("/api/v1/orders/".length())));
                    }
                    yield 200;
                }
            };
            return CompletableFuture.completedFuture(httpResponse(status));
        });
        var cartRevision = new AtomicInteger();
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            int status = call.getArgument(1);
            if (route == ShopRoute.REGISTER && status == 201) {
                return json.jsonMapper().createObjectNode().put("id", 55L);
            }
            if (route == ShopRoute.LOGIN && status == 200) {
                return tokenBody("jwt-full-flow");
            }
            if ((route == ShopRoute.CART || route == ShopRoute.CART_ITEM || route == ShopRoute.CART_COUPON)
                    && status == 200) {
                long rev = cartRevision.incrementAndGet();
                return json.jsonMapper().createObjectNode().put("revision", rev).put("total", rev * 1000L);
            }
            if (route == ShopRoute.CHECKOUT && status == 201) {
                int n = checkoutCalls.incrementAndGet();
                return n <= 2 ? orderBody(101L, 3, 3000L) : orderBody(102L, 4, 4000L);
            }
            if (route == ShopRoute.ORDER && status == 200) {
                return readOrderId.get() == 102L
                        ? orderBody(102L, 4, 4000L) : orderBody(101L, 3, 3000L);
            }
            return json.jsonMapper().createObjectNode();
        });

        var session = new BenignSession("full-flow", "198.51.100.30", List.of(
                new BenignAction.Register("new_user_1", "password-secret", "User", "bad-email", 400),
                new BenignAction.Register("new_user_1", "password-secret", "User", "new_user_1@example.com", 201),
                BenignAction.Login.expecting("new_user_1@example.com", "password-secret", 400),
                BenignAction.Login.expecting("new_user_1", "wrong-pass1", 401),
                BenignAction.Login.expecting("new_user_1", "password-secret", 200, 429),
                BenignAction.GetProfile.registered(),
                new BenignAction.GetProfile(55L),
                new BenignAction.BrowseCatalog("Keyboard"),
                new BenignAction.SetCartItem(1L, 2),
                new BenignAction.SelectCoupon("TYPO_CODE", 404),
                new BenignAction.SelectCoupon("VALID10", 200),
                new BenignAction.GetCart(),
                new BenignAction.Checkout("idemp-key-000001"),
                new BenignAction.RetryCheckout(),
                new BenignAction.SetCartItem(2L, 1),
                new BenignAction.Checkout("idemp-key-000002"),
                BenignAction.GetOrder.created(0),
                BenignAction.GetOrder.created(1),
                BenignAction.GetOrder.byId(101L),
                BenignAction.GetOrder.latest()));

        var evidence = run(GatewayTarget.PROTECTED, List.of(session));

        assertThat(evidence).singleElement().satisfies(entry -> {
            assertThat(entry.profile()).isEqualTo("full-flow");
            assertThat(entry.login()).isEqualTo("new_user_1");
            assertThat(entry.plannedSteps()).isEqualTo(20);
            assertThat(entry.steps()).hasSize(20);
            assertThat(entry.completedAsExpected()).isTrue();
            assertThat(entry.rateLimited()).isFalse();
        });
        var sent = capturedRequests(20);
        assertThat(sent.get(5).uri().getRawPath()).isEqualTo("/api/v1/users/55");
        assertThat(sent.get(6).uri().getRawPath()).isEqualTo("/api/v1/users/55");
        assertThat(sent.get(12).headers().firstValue("Idempotency-Key")).contains("idemp-key-000001");
        assertThat(sent.get(13).headers().firstValue("Idempotency-Key")).contains("idemp-key-000001");
        assertThat(bodyOf(sent.get(12))).isEqualTo("{\"cartRevision\":3,\"quotedTotal\":3000}");
        assertThat(bodyOf(sent.get(13))).isEqualTo("{\"cartRevision\":3,\"quotedTotal\":3000}");
        assertThat(sent.get(15).headers().firstValue("Idempotency-Key")).contains("idemp-key-000002");
        assertThat(bodyOf(sent.get(15))).isEqualTo("{\"cartRevision\":4,\"quotedTotal\":4000}");
        assertThat(sent.get(16).uri().getRawPath()).isEqualTo("/api/v1/orders/101");
        assertThat(sent.get(17).uri().getRawPath()).isEqualTo("/api/v1/orders/102");
        assertThat(sent.get(18).uri().getRawPath()).isEqualTo("/api/v1/orders/101");
        assertThat(sent.get(19).uri().getRawPath()).isEqualTo("/api/v1/orders/102");
        assertThat(evidence.toString()).doesNotContain("password-secret", "wrong-pass1", "jwt-full-flow");
    }

    @Test
    void completesSessionGracefullyWhenExpectedRateLimitStopsLoginAndContinuesNextSession() {
        var loginAttempts = new AtomicInteger();
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(call -> {
            HttpRequest req = call.getArgument(0);
            if (req.uri().getRawPath().equals("/api/v1/auth/login")) {
                int attempt = loginAttempts.incrementAndGet();
                int status = switch (attempt) {
                    case 1, 2, 3 -> 401;
                    case 4 -> 429;
                    default -> 200;
                };
                return CompletableFuture.completedFuture(httpResponse(status));
            }
            return CompletableFuture.completedFuture(httpResponse(200));
        });
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            int status = call.getArgument(1);
            return route == ShopRoute.LOGIN && status == 200 ? tokenBody("next-jwt") : json.jsonMapper().createObjectNode();
        });

        var rateLimitedSession = new BenignSession("forgot-password", "198.51.100.10", List.of(
                BenignAction.Login.expecting("cs_benign_01", "wrong-pass1", 401),
                BenignAction.Login.expecting("cs_benign_01", "wrong-pass2", 401),
                BenignAction.Login.expecting("cs_benign_01", "wrong-pass3", 401),
                BenignAction.Login.expecting("cs_benign_01", "password-secret", 200, 429),
                new BenignAction.BrowseCatalog("Mouse")));
        var nextSession = BenignSession.shopper("198.51.100.11", "bola_benign_01", "password-two", "Lamp", 2L, 1);

        var evidence = run(GatewayTarget.PROTECTED, List.of(rateLimitedSession, nextSession));

        assertThat(evidence).hasSize(2);
        assertThat(evidence.get(0)).satisfies(entry -> {
            assertThat(entry.completedAsExpected()).isTrue();
            assertThat(entry.rateLimited()).isTrue();
            assertThat(entry.plannedSteps()).isEqualTo(5);
            assertThat(entry.steps()).hasSize(4);
            assertThat(entry.steps().getLast().status()).isEqualTo(429);
        });
        assertThat(evidence.get(1)).satisfies(entry -> {
            assertThat(entry.completedAsExpected()).isTrue();
            assertThat(entry.rateLimited()).isFalse();
            assertThat(entry.steps()).hasSize(3);
        });
        capturedRequests(7);
    }

    @ParameterizedTest
    @EnumSource(GatewayTarget.class)
    void allowsApostropheCatalog500OnlyOnVulnerableTarget(GatewayTarget target) {
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(call -> {
            HttpRequest req = call.getArgument(0);
            int status = req.uri().getRawPath().equals("/api/v1/products") ? 500 : 200;
            return CompletableFuture.completedFuture(httpResponse(status));
        });
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            return route == ShopRoute.LOGIN ? tokenBody("jwt-sqli-benign") : json.jsonMapper().createObjectNode();
        });
        var session = new BenignSession("special-chars-search", "198.51.100.19", List.of(
                new BenignAction.Login("cs_benign_01", "password-secret"),
                new BenignAction.BrowseCatalog("developer's"),
                new BenignAction.SetCartItem(1L, 1)));

        var evidence = run(target, List.of(session));

        assertThat(evidence).singleElement().satisfies(entry -> {
            assertThat(entry.completedAsExpected()).isEqualTo(target == GatewayTarget.VULNERABLE);
            assertThat(entry.steps()).hasSize(target == GatewayTarget.VULNERABLE ? 3 : 2);
        });
    }

    @Test
    void preservesCompletedSessionEvidenceWhenRunStopsBeforeNextExecute() {
        var run = new RunContext(trialId, runId, Duration.ofMinutes(1));
        var calls = new AtomicInteger();
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(_ -> {
            int n = calls.incrementAndGet();
            if (n == 3) {
                run.cancel();
            }
            return CompletableFuture.completedFuture(httpResponse(200));
        });
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            return route == ShopRoute.LOGIN ? tokenBody("jwt-cancel") : json.jsonMapper().createObjectNode();
        });
        var first = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-one", null, 1L, 1);
        var second = BenignSession.shopper("198.51.100.11", "bola_benign_01", "password-two", null, 2L, 1);

        var evidence = scenario.run(run, GatewayTarget.PROTECTED, List.of(first, second));
        assertThat(run.finish().steps()).hasSize(3);
        assertThat(evidence).singleElement().satisfies(entry -> {
            assertThat(entry.completedAsExpected()).isTrue();
            assertThat(entry.steps()).hasSize(3);
        });
    }

    @Test
    void abortsSessionWhenUnexpectedRateLimitOccursOrCheckoutBodyLacksOrderId() {
        when(client.<byte[]>sendAsync(any(), any()))
                .thenAnswer(_ -> CompletableFuture.completedFuture(httpResponse(429)));
        when(validator.validateResponse(any(), anyInt(), any(), any(), any()))
                .thenReturn(json.jsonMapper().createObjectNode());

        var strictLogin = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-secret", null, 1L, 1);
        var evidence = run(GatewayTarget.PROTECTED, List.of(strictLogin));

        assertThat(evidence).singleElement().satisfies(entry -> {
            assertThat(entry.completedAsExpected()).isFalse();
            assertThat(entry.rateLimited()).isFalse();
            assertThat(entry.steps()).hasSize(1);
        });
    }

    @Test
    void recordsExecutedLoginInsteadOfUnreachedPlannedLoginAndPropagatesFamily() {
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(call -> {
            HttpRequest req = call.getArgument(0);
            int status = req.uri().getRawPath().equals("/api/v1/cart") ? 500 : 200;
            return CompletableFuture.completedFuture(httpResponse(status));
        });
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            return route == ShopRoute.LOGIN ? tokenBody("jwt-alice") : json.jsonMapper().createObjectNode();
        });
        var session = new BenignSession("custom", "BOLA", "198.51.100.25", List.of(
                new BenignAction.Login("alice_01", "password-one"),
                new BenignAction.GetCart(),
                new BenignAction.Login("bob_01", "password-two")));

        var evidence = run(GatewayTarget.PROTECTED, List.of(session));

        assertThat(evidence).singleElement().satisfies(entry -> {
            assertThat(entry.family()).isEqualTo("BOLA");
            assertThat(entry.login()).isEqualTo("alice_01");
            assertThat(entry.completedAsExpected()).isFalse();
            assertThat(entry.isSuccessful()).isFalse();
            assertThat(entry.steps()).hasSize(2);
        });
    }

    @Test
    void propagatesStorageFailureAndStopsRun() {
        respondAllOk("benign-jwt");
        var failure = new IllegalStateException("Result storage unavailable");
        doThrow(failure).when(sink).save(any());
        var session = BenignSession.shopper("198.51.100.10", "cs_benign_01", "password-secret", null, 1L, 1);

        assertThatThrownBy(() -> run(GatewayTarget.PROTECTED, List.of(session)))
                .isSameAs(failure);

        capturedRequests(1);
    }

    private List<BenignUserScenario.SessionEvidence> run(GatewayTarget target, List<BenignSession> sessions) {
        var run = new RunContext(trialId, runId, Duration.ofMinutes(1));
        var evidence = scenario.run(run, target, sessions);
        int executedCount = evidence.stream().mapToInt(entry -> entry.steps().size()).sum();
        assertThat(run.finish().steps()).hasSize(executedCount);
        return evidence;
    }

    private void respondAllOk(String token) {
        when(client.<byte[]>sendAsync(any(), any())).thenAnswer(_ -> CompletableFuture.completedFuture(httpResponse(200)));
        when(validator.validateResponse(any(), anyInt(), any(), any(), any())).thenAnswer(call -> {
            ShopRoute route = call.getArgument(0);
            return route == ShopRoute.LOGIN ? tokenBody(token) : json.jsonMapper().createObjectNode();
        });
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<byte[]> httpResponse(int status) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        return response;
    }

    private JsonNode tokenBody(String token) {
        return json.jsonMapper().createObjectNode()
                .put("accessToken", token).put("tokenType", "Bearer").put("expiresIn", 900);
    }

    private JsonNode orderBody(long orderId, long cartRevision, long total) {
        var order = json.jsonMapper().createObjectNode()
                .put("id", orderId)
                .put("userId", 9L)
                .put("cartId", 9L)
                .put("cartRevision", cartRevision)
                .put("subtotal", total)
                .put("discount", 0L)
                .put("total", total)
                .put("currency", "RUB");
        order.putArray("items").addObject()
                .put("productId", 1L).put("name", "Item").put("quantity", 1)
                .put("unitPrice", total).put("lineTotal", total);
        return order;
    }

    private List<HttpRequest> capturedRequests(int count) {
        var captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(count)).sendAsync(captor.capture(), any());
        return captor.getAllValues();
    }

    private static String bodyOf(HttpRequest request) {
        var publisher = request.bodyPublisher().orElse(null);
        if (publisher == null || publisher.contentLength() == 0) {
            return null;
        }
        var out = new ByteArrayOutputStream();
        publisher.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                byte[] bytes = new byte[item.remaining()];
                item.get(bytes);
                out.writeBytes(bytes);
            }

            @Override
            public void onError(Throwable throwable) {
                throw new AssertionError(throwable);
            }

            @Override
            public void onComplete() {
            }
        });
        return out.toString(StandardCharsets.UTF_8);
    }
}
