package lab.control.runner;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import lab.contracts.json.ContractJsonCodec;
import lab.control.fixture.FixtureGenerator;
import lab.control.fixture.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenignUserHttpTest {
    private static final Instant BASE_TIME = Instant.parse("2026-10-25T12:00:00Z");
    private static final Pattern LOGIN_PATTERN = Pattern.compile("[a-z0-9_]{3,32}");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(".+@.+\\..+");

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private final FixtureManifest manifest = new FixtureGenerator(codec, 26, 200, 3).generate(42, BASE_TIME);
    private final List<FixtureUser> benignUsers = manifest.usersByRole(FixtureUserRole.CS_BENIGN);
    private final List<FixtureProduct> publishedProducts = manifest.products().stream()
            .filter(FixtureProduct::published).toList();
    private final List<ObservedRequest> observed = Collections.synchronizedList(new ArrayList<>());
    private MockShopState shopState;

    @BeforeEach
    void resetState() {
        observed.clear();
        shopState = new MockShopState(manifest, false);
    }

    @ParameterizedTest
    @EnumSource(GatewayTarget.class)
    @Timeout(30)
    void executesGeneratedBenignSessionsAcrossAllNineShopEndpoints(GatewayTarget target) throws Exception {
        shopState = new MockShopState(manifest, target == GatewayTarget.PROTECTED);
        var generator = new BenignSessionGenerator();
        int seed = findSeedWithEdgeCases(generator);
        List<BenignSession> sessions = generator.generate(
                manifest, Set.of("CREDENTIAL_STUFFING", "BOLA", "REPLAY"), seed, 120);
        int expectedPort = target == GatewayTarget.VULNERABLE ? 8081 : 8082;

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/", this::respond);
        server.start();
        try (var client = new RunnerConfiguration().runnerClient();
             var runner = new ScenarioRunner(Duration.ofSeconds(30))) {
            var observedPorts = Collections.synchronizedList(new ArrayList<Integer>());
            var transport = mockTransport(client, server, observedPorts);
            var validator = new ShopContractValidator(codec);
            List<StepResult> saved = Collections.synchronizedList(new ArrayList<>());
            var scenario = new BenignUserScenario(
                    new StepExecutor(transport, saved::add, validator),
                    new ShopRequests(validator, codec));

            UUID trialId = UUID.randomUUID();
            UUID runId = UUID.randomUUID();
            var evidenceRef = new AtomicReference<List<BenignUserScenario.SessionEvidence>>();

            var handle = runner.start(trialId, runId,
                    run -> evidenceRef.set(scenario.run(run, target, sessions)));
            RunResult completed = handle.completion().toCompletableFuture().get(15, TimeUnit.SECONDS);

            assertThat(completed.outcome()).isEqualTo(RunOutcome.COMPLETED);
            assertThat(completed.steps()).containsExactlyElementsOf(saved);
            assertThat(saved).allSatisfy(step -> assertThat(step.outcome()).isEqualTo(StepOutcome.RESPONSE));
            assertThat(saved).extracting(StepResult::requestId).doesNotHaveDuplicates();
            assertThat(observedPorts).hasSize(saved.size()).containsOnly(expectedPort);

            List<BenignUserScenario.SessionEvidence> evidence = evidenceRef.get();
            assertThat(evidence).hasSize(sessions.size()).allSatisfy(entry ->
                    assertThat(entry.completedAsExpected()).isTrue());

            BenignUserScenario.SessionEvidence forgotPassword = evidence.stream()
                    .filter(entry -> BenignProfile.FORGOT_PASSWORD.id().equals(entry.profile()))
                    .findFirst().orElseThrow();
            assertThat(forgotPassword.rateLimited()).isEqualTo(target == GatewayTarget.PROTECTED);

            Set<String> routes = saved.stream().map(StepResult::route).collect(java.util.stream.Collectors.toSet());
            assertThat(routes).contains(
                    "/api/v1/auth/register",
                    "/api/v1/auth/login",
                    "/api/v1/products",
                    "/api/v1/cart",
                    "/api/v1/cart/coupon",
                    "/api/v1/orders");
            assertThat(routes).anyMatch(r -> r.startsWith("/api/v1/users/"));
            assertThat(routes).anyMatch(r -> r.startsWith("/api/v1/cart/items/"));
            assertThat(routes).anyMatch(r -> r.startsWith("/api/v1/orders/"));

            String evidenceJson = codec.jsonMapper().writeValueAsString(evidence);
            for (FixtureUser user : manifest.users()) {
                assertThat(saved.toString()).doesNotContain(user.password(), token(user.id()));
                assertThat(evidenceJson).doesNotContain(
                        user.password(), token(user.id()), "\"password\"", "\"accessToken\"");
            }
        } finally {
            server.stop(0);
        }
    }

    private int findSeedWithEdgeCases(BenignSessionGenerator generator) {
        for (int seed = 0; seed < 100; seed++) {
            List<BenignSession> plan = generator.generate(
                    manifest, Set.of("CREDENTIAL_STUFFING", "BOLA", "REPLAY"), seed, 120);
            boolean hasThreeErrors = plan.stream()
                    .filter(s -> BenignProfile.FORGOT_PASSWORD.id().equals(s.profile()))
                    .anyMatch(s -> s.actions().stream()
                            .filter(BenignAction.Login.class::isInstance)
                            .map(BenignAction.Login.class::cast)
                            .filter(l -> l.expectedStatuses().contains(401))
                            .count() == 3);
            boolean hasApostropheQuery = plan.stream()
                    .filter(s -> BenignProfile.SPECIAL_CHARS_SEARCH.id().equals(s.profile()))
                    .anyMatch(s -> s.actions().stream()
                            .filter(BenignAction.BrowseCatalog.class::isInstance)
                            .map(BenignAction.BrowseCatalog.class::cast)
                            .anyMatch(b -> b.query() != null && b.query().contains("'")));
            if (hasThreeErrors && hasApostropheQuery) {
                return seed;
            }
        }
        throw new AssertionError("No seed produced both 3 forgot-password errors and an apostrophe search");
    }

    private HttpClient mockTransport(HttpClient client, HttpServer server, List<Integer> observedPorts) {
        var transport = mock(HttpClient.class);
        when(transport.<byte[]>sendAsync(any(HttpRequest.class), any())).thenAnswer(invocation -> {
            HttpRequest original = invocation.getArgument(0);
            HttpResponse.BodyHandler<byte[]> handler = invocation.getArgument(1);
            observedPorts.add(original.uri().getPort());
            String pathAndQuery = original.uri().getRawQuery() == null
                    ? original.uri().getRawPath()
                    : original.uri().getRawPath() + "?" + original.uri().getRawQuery();
            var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                            + server.getAddress().getPort() + pathAndQuery))
                    .timeout(original.timeout().orElseThrow())
                    .method(original.method(), original.bodyPublisher().orElseThrow());
            original.headers().map().forEach((name, values) -> values.forEach(value -> builder.header(name, value)));
            return client.sendAsync(builder.build(), handler);
        });
        return transport;
    }

    @ParameterizedTest
    @EnumSource(GatewayTarget.class)
    @Timeout(30)
    void executesBenignSessionsFromFixturesThroughScenarioRunnerAndSelectedGateway(GatewayTarget target) throws Exception {
        int expectedPort = target == GatewayTarget.VULNERABLE ? 8081 : 8082;
        List<BenignSession> sessions = buildSessionsFromManifest();
        assertThat(sessions).hasSize(3);

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/", this::respond);
        server.start();
        try (var client = new RunnerConfiguration().runnerClient();
             var runner = new ScenarioRunner(Duration.ofSeconds(30))) {
            var observedPorts = Collections.synchronizedList(new ArrayList<Integer>());
            var transport = mock(HttpClient.class);
            when(transport.<byte[]>sendAsync(any(HttpRequest.class), any())).thenAnswer(invocation -> {
                HttpRequest original = invocation.getArgument(0);
                HttpResponse.BodyHandler<byte[]> handler = invocation.getArgument(1);
                observedPorts.add(original.uri().getPort());
                String pathAndQuery = original.uri().getRawQuery() == null
                        ? original.uri().getRawPath()
                        : original.uri().getRawPath() + "?" + original.uri().getRawQuery();
                var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                                + server.getAddress().getPort() + pathAndQuery))
                        .timeout(original.timeout().orElseThrow())
                        .method(original.method(), original.bodyPublisher().orElseThrow());
                original.headers().map().forEach((name, values) -> values.forEach(value -> builder.header(name, value)));
                return client.sendAsync(builder.build(), handler);
            });

            var validator = new ShopContractValidator(codec);
            List<StepResult> saved = Collections.synchronizedList(new ArrayList<>());
            var scenario = new BenignUserScenario(
                    new StepExecutor(transport, saved::add, validator),
                    new ShopRequests(validator, codec));

            UUID trialId = UUID.randomUUID();
            UUID runId = UUID.randomUUID();
            var evidenceRef = new AtomicReference<List<BenignUserScenario.SessionEvidence>>();

            var handle = runner.start(trialId, runId,
                    run -> evidenceRef.set(scenario.run(run, target, sessions)));
            RunResult completed = handle.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);

            assertThat(completed.outcome()).isEqualTo(RunOutcome.COMPLETED);
            assertThat(completed.trialId()).isEqualTo(trialId);
            assertThat(completed.runId()).isEqualTo(runId);
            assertThat(completed.startedSteps()).isEqualTo(9);
            assertThat(completed.steps()).hasSize(9).containsExactlyElementsOf(saved);
            assertThat(saved).allSatisfy(step -> {
                assertThat(step.trialId()).isEqualTo(trialId);
                assertThat(step.runId()).isEqualTo(runId);
                assertThat(step.target()).isEqualTo(target);
                assertThat(step.outcome()).isEqualTo(StepOutcome.RESPONSE);
                assertThat(step.status()).isEqualTo(200);
            });
            assertThat(saved).extracting(StepResult::requestId).doesNotHaveDuplicates();
            assertThat(observedPorts).hasSize(9).containsOnly(expectedPort);

            List<BenignUserScenario.SessionEvidence> evidence = evidenceRef.get();
            assertThat(evidence).hasSize(3);
            for (int i = 0; i < sessions.size(); i++) {
                assertThat(evidence.get(i).clientIp()).isEqualTo(sessions.get(i).clientIp());
                assertThat(evidence.get(i).login()).isEqualTo(benignUsers.get(i).login());
                assertThat(evidence.get(i).plannedSteps()).isEqualTo(3);
                assertThat(evidence.get(i).steps()).hasSize(3);
            }

            assertThat(observed).hasSize(9);
            assertThat(observed).extracting(ObservedRequest::requestId)
                    .containsExactlyElementsOf(saved.stream().map(step -> step.requestId().toString()).toList());
            assertThat(observed).extracting(ObservedRequest::sourceIp)
                    .containsExactly(
                            "198.51.100.10", "198.51.100.10", "198.51.100.10",
                            "198.51.100.11", "198.51.100.11", "198.51.100.11",
                            "198.51.100.12", "198.51.100.12", "198.51.100.12")
                    .doesNotContain("192.0.2.1");
            assertThat(observed.get(1).rawQuery()).isNotNull().startsWith("q=");
            assertThat(observed.get(4).rawQuery()).isNotNull().startsWith("q=");
            assertThat(observed.get(7).rawQuery()).isNull();

            String evidenceJson = codec.jsonMapper().writeValueAsString(evidence);
            for (FixtureUser user : benignUsers) {
                assertThat(saved.toString()).doesNotContain(user.password(), token(user));
                assertThat(completed.toString()).doesNotContain(user.password(), token(user));
                assertThat(evidence.toString()).doesNotContain(user.password(), token(user));
                assertThat(evidenceJson).doesNotContain(user.password(), token(user), "password", "accessToken");
            }
        } finally {
            server.stop(0);
        }
    }

    private List<BenignSession> buildSessionsFromManifest() {
        List<BenignSession> sessions = new ArrayList<>(benignUsers.size());
        for (int i = 0; i < benignUsers.size(); i++) {
            FixtureUser user = benignUsers.get(i);
            FixtureProduct product = publishedProducts.get(i % publishedProducts.size());
            String query = switch (i) {
                case 0 -> product.name().split("\\s+")[0];
                case 1 -> product.name();
                default -> null;
            };
            sessions.add(BenignSession.shopper(
                    "198.51.100." + (10 + i), user.login(), user.password(), query, product.id(), i + 1));
        }
        return sessions;
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String path = exchange.getRequestURI().getRawPath();
            String rawQuery = exchange.getRequestURI().getRawQuery();
            String requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            String idempotencyKey = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            observed.add(new ObservedRequest(exchange.getRequestMethod(), path, rawQuery, body, authorization,
                    exchange.getRequestHeaders().getFirst("X-Forwarded-For"), requestId));
            exchange.getResponseHeaders().set("X-Request-Id", requestId);

            if (path.equals("/api/v1/auth/register") && exchange.getRequestMethod().equals("POST")) {
                handleRegister(exchange, body, requestId);
                return;
            }
            if (path.equals("/api/v1/auth/login") && exchange.getRequestMethod().equals("POST")) {
                handleLogin(exchange, body, requestId);
                return;
            }
            MockUser user = shopState.userByAuthorization(authorization);
            if (user == null) {
                writeProblem(exchange, 401, "UNAUTHORIZED", requestId);
                return;
            }
            if (path.startsWith("/api/v1/users/") && exchange.getRequestMethod().equals("GET")) {
                handleGetUser(exchange, user, path, requestId);
                return;
            }
            if (path.equals("/api/v1/products") && exchange.getRequestMethod().equals("GET")) {
                handleProducts(exchange, rawQuery, requestId);
                return;
            }
            if (path.equals("/api/v1/cart") && exchange.getRequestMethod().equals("GET")) {
                write(exchange, 200, "application/json", cartNode(shopState.cart(user.id())));
                return;
            }
            if (path.startsWith("/api/v1/cart/items/") && exchange.getRequestMethod().equals("PUT")) {
                handleCartItem(exchange, user, path, body, requestId);
                return;
            }
            if (path.equals("/api/v1/cart/coupon") && exchange.getRequestMethod().equals("PUT")) {
                handleSelectCoupon(exchange, user, body, requestId);
                return;
            }
            if (path.equals("/api/v1/orders") && exchange.getRequestMethod().equals("POST")) {
                handleCheckout(exchange, user, body, idempotencyKey, requestId);
                return;
            }
            if (path.startsWith("/api/v1/orders/") && exchange.getRequestMethod().equals("GET")) {
                handleGetOrder(exchange, user, path, requestId);
                return;
            }
            writeProblem(exchange, 404, "NOT_FOUND", requestId);
        }
    }

    private void handleRegister(HttpExchange exchange, String body, String requestId) throws IOException {
        JsonNode req = codec.jsonMapper().readTree(body);
        String login = req.path("login").asString("").trim().toLowerCase(Locale.ROOT);
        String email = req.path("email").asString("").trim().toLowerCase(Locale.ROOT);
        String name = req.path("name").asString("").trim();
        String password = req.path("password").asString("");
        if (!LOGIN_PATTERN.matcher(login).matches() || !EMAIL_PATTERN.matcher(email).matches()
                || name.isEmpty() || password.getBytes(StandardCharsets.UTF_8).length < 8) {
            writeProblem(exchange, 400, "INVALID_REQUEST", requestId);
            return;
        }
        MockUser created = shopState.register(login, password, name, email);
        if (created == null) {
            writeProblem(exchange, 409, "CONFLICT", requestId);
            return;
        }
        write(exchange, 201, "application/json", userNode(created));
    }

    private void handleLogin(HttpExchange exchange, String body, String requestId) throws IOException {
        JsonNode credentials = codec.jsonMapper().readTree(body);
        String rawLogin = credentials.path("login").asString("");
        String login = rawLogin.trim().toLowerCase(Locale.ROOT);
        String password = credentials.path("password").asString("");
        if (!LOGIN_PATTERN.matcher(login).matches() || password.getBytes(StandardCharsets.UTF_8).length < 8) {
            writeProblem(exchange, 400, "INVALID_REQUEST", requestId);
            return;
        }
        if (shopState.isAccountBackedOff(login)) {
            writeProblem(exchange, 429, "RATE_LIMITED", requestId);
            return;
        }
        MockUser user = shopState.userByLogin(login);
        if (user != null && user.password().equals(password)) {
            shopState.recordLoginSuccess(login);
            write(exchange, 200, "application/json", codec.jsonMapper().createObjectNode()
                    .put("accessToken", token(user.id()))
                    .put("tokenType", "Bearer")
                    .put("expiresIn", 900));
            return;
        }
        shopState.recordLoginFailure(login);
        writeProblem(exchange, 401, "UNAUTHORIZED", requestId);
    }

    private void handleGetUser(HttpExchange exchange, MockUser actor, String path, String requestId)
            throws IOException {
        long requestedId = Long.parseLong(path.substring("/api/v1/users/".length()));
        if (requestedId != actor.id()) {
            writeProblem(exchange, 404, "NOT_FOUND", requestId);
            return;
        }
        write(exchange, 200, "application/json", userNode(actor));
    }

    private void handleProducts(HttpExchange exchange, String rawQuery, String requestId) throws IOException {
        String filter = rawQuery != null && rawQuery.startsWith("q=")
                ? URLDecoder.decode(rawQuery.substring(2), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT)
                : "";
        if (!shopState.protectedMode && filter.contains("'")) {
            writeProblem(exchange, 500, "INTERNAL_ERROR", requestId);
            return;
        }
        ArrayNode items = codec.jsonMapper().createArrayNode();
        for (FixtureProduct product : publishedProducts) {
            if (filter.isEmpty()
                    || product.name().toLowerCase(Locale.ROOT).contains(filter)
                    || product.description().toLowerCase(Locale.ROOT).contains(filter)) {
                items.add(codec.jsonMapper().createObjectNode()
                        .put("id", product.id())
                        .put("name", product.name())
                        .put("description", product.description())
                        .put("price", product.price())
                        .put("currency", "RUB"));
            }
        }
        write(exchange, 200, "application/json", items);
    }

    private void handleCartItem(HttpExchange exchange, MockUser user, String path,
                                String body, String requestId) throws IOException {
        long productId = Long.parseLong(path.substring("/api/v1/cart/items/".length()));
        var product = publishedProducts.stream().filter(p -> p.id() == productId).findFirst();
        if (product.isEmpty()) {
            writeProblem(exchange, 404, "NOT_FOUND", requestId);
            return;
        }
        int quantity = codec.jsonMapper().readTree(body).get("quantity").intValue();
        MockCart cart = shopState.cart(user.id());
        Integer previous = cart.items.put(productId, quantity);
        if (!Objects.equals(previous, quantity)) {
            cart.revision++;
        }
        write(exchange, 200, "application/json", cartNode(cart));
    }

    private void handleSelectCoupon(HttpExchange exchange, MockUser user, String body, String requestId)
            throws IOException {
        String code = codec.jsonMapper().readTree(body).path("code").asString("").trim().toUpperCase(Locale.ROOT);
        FixtureCoupon coupon = shopState.couponByCode(code);
        if (coupon == null) {
            writeProblem(exchange, 404, "NOT_FOUND", requestId);
            return;
        }
        MockCart cart = shopState.cart(user.id());
        if (!Objects.equals(cart.coupon, coupon)) {
            cart.coupon = coupon;
            cart.revision++;
        }
        write(exchange, 200, "application/json", cartNode(cart));
    }

    private void handleCheckout(HttpExchange exchange, MockUser user, String body,
                                String idempotencyKey, String requestId) throws IOException {
        if (idempotencyKey == null || idempotencyKey.length() < 16) {
            writeProblem(exchange, 400, "INVALID_REQUEST", requestId);
            return;
        }
        JsonNode req = codec.jsonMapper().readTree(body);
        long cartRevision = req.get("cartRevision").asLong();
        long quotedTotal = req.get("quotedTotal").asLong();
        String replayKey = user.id() + ":" + idempotencyKey;
        if (shopState.protectedMode && shopState.idempotentOrders.containsKey(replayKey)) {
            exchange.getResponseHeaders().set("Idempotency-Replayed", "true");
            write(exchange, 201, "application/json", shopState.idempotentOrders.get(replayKey));
            return;
        }
        MockCart cart = shopState.cart(user.id());
        if (cart.items.isEmpty() || cart.revision != cartRevision) {
            writeProblem(exchange, 409, "CONFLICT", requestId);
            return;
        }
        JsonNode cartJson = cartNode(cart);
        long total = cartJson.get("total").asLong();
        if (total != quotedTotal) {
            writeProblem(exchange, 409, "CONFLICT", requestId);
            return;
        }
        long orderId = shopState.nextOrderId();
        var order = codec.jsonMapper().createObjectNode()
                .put("id", orderId)
                .put("userId", user.id())
                .put("cartId", user.id())
                .put("cartRevision", cartRevision)
                .put("subtotal", cartJson.get("subtotal").asLong())
                .put("discount", cartJson.get("discount").asLong())
                .put("total", total)
                .put("currency", "RUB")
                .put("createdAt", BASE_TIME.toString());
        order.set("items", cartJson.get("items"));
        if (cart.coupon != null && cart.coupon.kind() == FixtureCoupon.Kind.VALID) {
            order.putObject("coupon")
                    .put("code", cart.coupon.code())
                    .put("discountPercent", cart.coupon.discountPercent());
        } else {
            order.putNull("coupon");
        }
        shopState.orders.put(orderId, order);
        if (shopState.protectedMode) {
            shopState.idempotentOrders.put(replayKey, order);
            cart.items.clear();
            cart.coupon = null;
            cart.revision++;
        }
        exchange.getResponseHeaders().set("Idempotency-Replayed", "false");
        write(exchange, 201, "application/json", order);
    }

    private void handleGetOrder(HttpExchange exchange, MockUser user, String path, String requestId)
            throws IOException {
        long orderId = Long.parseLong(path.substring("/api/v1/orders/".length()));
        JsonNode order = shopState.orders.get(orderId);
        if (order == null || order.get("userId").asLong() != user.id()) {
            writeProblem(exchange, 404, "NOT_FOUND", requestId);
            return;
        }
        write(exchange, 200, "application/json", order);
    }

    private JsonNode userNode(MockUser user) {
        return codec.jsonMapper().createObjectNode()
                .put("id", user.id())
                .put("login", user.login())
                .put("name", user.name())
                .put("email", user.email());
    }

    private JsonNode cartNode(MockCart cart) {
        var node = codec.jsonMapper().createObjectNode()
                .put("id", cart.userId)
                .put("userId", cart.userId)
                .put("revision", cart.revision)
                .put("currency", "RUB")
                .put("updatedAt", BASE_TIME.toString());
        ArrayNode items = node.putArray("items");
        long subtotal = 0;
        for (var entry : cart.items.entrySet()) {
            FixtureProduct product = publishedProducts.stream()
                    .filter(p -> p.id() == entry.getKey()).findFirst().orElseThrow();
            long lineTotal = product.price() * entry.getValue();
            subtotal += lineTotal;
            items.addObject()
                    .put("productId", product.id())
                    .put("name", product.name())
                    .put("quantity", entry.getValue())
                    .put("unitPrice", product.price())
                    .put("lineTotal", lineTotal);
        }
        long discount = 0;
        if (cart.coupon != null) {
            String eligibility = switch (cart.coupon.kind()) {
                case EXPIRED -> "EXPIRED";
                case EXHAUSTED -> "EXHAUSTED";
                default -> "VALID";
            };
            if ("VALID".equals(eligibility)) {
                discount = Math.floorDiv(subtotal * cart.coupon.discountPercent(), 100L);
            }
            node.putObject("coupon")
                    .put("code", cart.coupon.code())
                    .put("discountPercent", cart.coupon.discountPercent())
                    .put("eligibility", eligibility);
        } else {
            node.putNull("coupon");
        }
        node.put("subtotal", subtotal);
        node.put("discount", discount);
        node.put("total", subtotal - discount);
        return node;
    }

    private void writeProblem(HttpExchange exchange, int status, String code, String requestId) throws IOException {
        write(exchange, status, "application/problem+json", codec.jsonMapper().createObjectNode()
                .put("type", "urn:lab:problem:http-error")
                .put("title", code)
                .put("status", status)
                .put("code", code)
                .put("requestId", requestId));
    }

    private void write(HttpExchange exchange, int status, String contentType, JsonNode body) throws IOException {
        byte[] bytes = codec.jsonMapper().writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Connection", "close");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String token(FixtureUser user) {
        return token(user.id());
    }

    private static String token(long userId) {
        return "fixture-benign-token-" + userId;
    }

    private record MockUser(long id, String login, String password, String name, String email) {
    }

    private static final class MockCart {
        private final long userId;
        private long revision;
        private FixtureCoupon coupon;
        private final Map<Long, Integer> items = new LinkedHashMap<>();

        private MockCart(long userId, long revision) {
            this.userId = userId;
            this.revision = revision;
        }
    }

    private final class MockShopState {
        private final boolean protectedMode;
        private final Map<Long, MockUser> usersById = new ConcurrentHashMap<>();
        private final Map<String, MockUser> usersByLogin = new ConcurrentHashMap<>();
        private final Set<String> emails = ConcurrentHashMap.newKeySet();
        private final Map<Long, MockCart> carts = new ConcurrentHashMap<>();
        private final Map<String, FixtureCoupon> couponsByCode = new HashMap<>();
        private final Map<Long, JsonNode> orders = new ConcurrentHashMap<>();
        private final Map<String, JsonNode> idempotentOrders = new ConcurrentHashMap<>();
        private final Map<String, Integer> accountFailures = new ConcurrentHashMap<>();
        private final AtomicLong userIdSeq = new AtomicLong();
        private final AtomicLong orderIdSeq = new AtomicLong();

        private MockShopState(FixtureManifest manifest, boolean protectedMode) {
            this.protectedMode = protectedMode;
            long maxUserId = 0;
            for (FixtureUser u : manifest.users()) {
                var user = new MockUser(u.id(), u.login(), u.password(), u.name(), u.email());
                usersById.put(user.id(), user);
                usersByLogin.put(user.login(), user);
                emails.add(user.email().toLowerCase(Locale.ROOT));
                maxUserId = Math.max(maxUserId, u.id());
            }
            userIdSeq.set(maxUserId);
            for (FixtureCart c : manifest.carts()) {
                var cart = new MockCart(c.userId(), c.revision());
                for (FixtureCart.Item item : c.items()) {
                    cart.items.put(item.productId(), item.quantity());
                }
                carts.put(c.userId(), cart);
            }
            for (FixtureCoupon c : manifest.coupons()) {
                couponsByCode.put(c.code().toUpperCase(Locale.ROOT), c);
            }
            long maxOrderId = 0;
            for (FixtureOrder o : manifest.orders()) {
                orders.put(o.id(), codec.jsonMapper().readTree(o.responseBody()));
                maxOrderId = Math.max(maxOrderId, o.id());
            }
            orderIdSeq.set(maxOrderId);
        }

        private MockUser userByAuthorization(String authorization) {
            if (authorization == null || !authorization.startsWith("Bearer fixture-benign-token-")) {
                return null;
            }
            long id = Long.parseLong(authorization.substring("Bearer fixture-benign-token-".length()));
            return usersById.get(id);
        }

        private MockUser userByLogin(String login) {
            return usersByLogin.get(login);
        }

        private synchronized MockUser register(String login, String password, String name, String email) {
            if (usersByLogin.containsKey(login) || emails.contains(email)) {
                return null;
            }
            long id = userIdSeq.incrementAndGet();
            var user = new MockUser(id, login, password, name, email);
            usersById.put(id, user);
            usersByLogin.put(login, user);
            emails.add(email);
            carts.put(id, new MockCart(id, 0));
            return user;
        }

        private MockCart cart(long userId) {
            return carts.computeIfAbsent(userId, id -> new MockCart(id, 0));
        }

        private FixtureCoupon couponByCode(String code) {
            return couponsByCode.get(code);
        }

        private long nextOrderId() {
            return orderIdSeq.incrementAndGet();
        }

        private boolean isAccountBackedOff(String login) {
            return protectedMode && accountFailures.getOrDefault(login, 0) >= 3;
        }

        private void recordLoginFailure(String login) {
            accountFailures.merge(login, 1, Integer::sum);
        }

        private void recordLoginSuccess(String login) {
            accountFailures.remove(login);
        }
    }

    private record ObservedRequest(String method, String path, String rawQuery, String body,
                                   String authorization, String sourceIp, String requestId) {
    }
}
