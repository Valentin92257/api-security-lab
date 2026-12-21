package lab.gateway.runtime;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.FileAppender;
import com.sun.net.httpserver.HttpServer;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.runtime.model.GatewayDecision;
import lab.contracts.runtime.model.GatewayDecisionPage;
import lab.gateway.detector.FakeDetector;
import lab.gateway.jwt.TestJwt;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"lab.gateway.additional-port=0", "lab.gateway.runtime.require-open-run=true",
                "lab.gateway.runtime.close-wait-timeout=500ms", "lab.gateway.proxy.timeout=5s",
                "lab.gateway.proxy.max-body-bytes=1024"})
class RuntimeApiTest {
    private static final String TOKEN = "test-gateway-runtime-token-0123456789";
    private static final JsonMapper JSON = new JsonMapper();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<CountDownLatch> RELEASE = new AtomicReference<>(new CountDownLatch(0));
    private static final AtomicReference<CountDownLatch> ENTERED = new AtomicReference<>(new CountDownLatch(0));
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static final HttpServer UPSTREAM = startUpstream();
    private static final FakeDetector DETECTOR = new FakeDetector();

    @LocalServerPort
    private int mainPort;

    @Autowired
    private TomcatServletWebServerFactory factory;

    private HttpClient client;
    private UUID runId;

    @DynamicPropertySource
    static void upstream(DynamicPropertyRegistry registry) {
        String origin = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        registry.add("lab.gateway.proxy.vulnerable-upstream", () -> origin);
        registry.add("lab.gateway.proxy.protected-upstream", () -> origin);
        registry.add("lab.gateway.detector.url", DETECTOR::url);
    }

    @BeforeEach
    void prepare() {
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        CALLS.set(0);
        runId = UUID.randomUUID();
    }

    @AfterEach
    void cleanup() throws Exception {
        RELEASE.get().countDown();
        runtime("POST", runId + "/close", null, TOKEN);
        client.close();
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
        DETECTOR.close();
        EXECUTOR.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Bearer wrong-token", "Basic dGVzdDp0ZXN0", "Bearer"})
    void requiresTheServiceBearer(String authorization) throws Exception {
        var response = runtime("PUT", runId.toString(), setup("PROTECTED"), authorization.isEmpty() ? null
                : authorization);
        assertProblem(response, 401, "UNAUTHORIZED");
        assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(response.body()).doesNotContain(TOKEN);
        assertThat(runtime("GET", runId.toString(), null, TOKEN).statusCode()).isEqualTo(404);
    }

    @Test
    void walksTheRunLifecycleOfTheContract() throws Exception {
        var prepared = runtime("PUT", runId.toString(), setup("PROTECTED"), TOKEN);
        JsonNode status = assertStatus(prepared, 201, "PREPARED", 0);
        String instanceId = status.get("instanceId").asString();
        assertThat(prepared.headers().firstValue("Cache-Control")).contains("no-store");

        assertStatus(runtime("PUT", runId.toString(), setup("PROTECTED"), TOKEN), 200, "PREPARED", 0);
        assertProblem(runtime("PUT", runId.toString(), setup("VULNERABLE"), TOKEN), 409, "CONFLICT");
        assertProblem(runtime("PUT", UUID.randomUUID().toString(), setup("PROTECTED"), TOKEN), 409, "CONFLICT");
        assertStatus(runtime("GET", runId.toString(), null, TOKEN), 200, "PREPARED", 0);

        String beforeOpen = UUID.randomUUID().toString();
        assertProblem(business(protectedPort(), beforeOpen), 503, "UNAVAILABLE");
        assertDecision(beforeOpen, "BLOCK", "RUN_NOT_OPEN");

        assertStatus(runtime("POST", runId + "/open", null, TOKEN), 200, "OPEN", 0);
        assertStatus(runtime("POST", runId + "/open", null, TOKEN), 200, "OPEN", 0);

        String admitted = UUID.randomUUID().toString();
        assertThat(business(protectedPort(), admitted).statusCode()).isEqualTo(200);
        assertDecision(admitted, "ALLOW", "RUN_OPEN");
        String otherRoute = UUID.randomUUID().toString();
        assertProblem(business(mainPort, otherRoute), 503, "UNAVAILABLE");
        assertDecision(otherRoute, "BLOCK", "ROUTE_NOT_IN_RUN");
        assertThat(CALLS.get()).isEqualTo(1);

        JsonNode closed = assertStatus(runtime("POST", runId + "/close", null, TOKEN), 200, "CLOSED", 1);
        var page = new ContractJsonCodec().read(runtime("GET", runId + "/decisions", null, TOKEN).body(),
                GatewayDecisionPage.class);
        assertThat(page.getItems()).containsExactly(
                new GatewayDecision(UUID.fromString(admitted), GatewayDecision.DecisionEnum.FORWARDED).shopStatus(200));
        assertThat(closed.get("instanceId").asString()).isEqualTo(instanceId);
        assertStatus(runtime("POST", runId + "/close", null, TOKEN), 200, "CLOSED", 1);
        assertProblem(runtime("POST", runId + "/open", null, TOKEN), 409, "CONFLICT");
        assertProblem(business(protectedPort(), UUID.randomUUID().toString()), 503, "UNAVAILABLE");
        assertThat(CALLS.get()).isEqualTo(1);

        UUID next = UUID.randomUUID();
        assertStatus(runtime("PUT", next.toString(), setup("VULNERABLE"), TOKEN), 201, "PREPARED", 0);
        assertStatus(runtime("POST", next + "/open", null, TOKEN), 200, "OPEN", 0);
        assertThat(business(mainPort, UUID.randomUUID().toString()).statusCode()).isEqualTo(200);
        assertStatus(runtime("POST", next + "/close", null, TOKEN), 200, "CLOSED", 1);
    }

    @Test
    void exposesOnlyClosedRunDecisionsToControlInStablePages() throws Exception {
        String path = runId + "/decisions";
        assertProblem(runtime("GET", path, null, null), 401, "UNAUTHORIZED");
        assertProblem(runtime("GET", path, null, TOKEN), 404, "NOT_FOUND");
        var status = assertStatus(runtime("PUT", runId.toString(), setup("PROTECTED"), TOKEN), 201, "PREPARED", 0);
        assertStatus(runtime("POST", runId + "/open", null, TOKEN), 200, "OPEN", 0);
        assertProblem(runtime("GET", path, null, TOKEN), 409, "CONFLICT");
        var forwarded = UUID.randomUUID();
        assertThat(send(request(protectedPort(), "/api/v1/cart", forwarded.toString()).GET().build()).statusCode())
                .isEqualTo(401);
        var id = UUID.randomUUID();
        var denied = request(protectedPort(), "/api/v1/cart", id.toString())
                .setHeader("Authorization", "Bearer invalid-secret").GET().build();
        assertThat(send(denied).statusCode()).isEqualTo(401);
        assertThat(CALLS.get()).isEqualTo(1);
        assertStatus(runtime("POST", runId + "/close", null, TOKEN), 200, "CLOSED", 2);
        assertProblem(runtime("GET", path + "?limit=0", null, TOKEN), 400, "INVALID_REQUEST");
        var codec = new ContractJsonCodec();
        var first = codec.read(runtime("GET", path + "?limit=1", null, TOKEN).body(), GatewayDecisionPage.class);
        assertThat(first.getInstanceId().toString()).isEqualTo(status.get("instanceId").asString());
        assertThat(first.getTotal()).isEqualTo(2);
        assertThat(first.getComplete()).isTrue();
        assertThat(first.getItems()).containsExactly(
                new GatewayDecision(forwarded, GatewayDecision.DecisionEnum.FORWARDED).shopStatus(401));
        String page = path + "?offset=1";
        var last = runtime("GET", page, null, TOKEN);
        assertThat(last.body()).doesNotContain("invalid-secret", TOKEN);
        assertThat(runtime("GET", page, null, TOKEN).body()).isEqualTo(last.body());
        assertThat(codec.read(last.body(), GatewayDecisionPage.class).getItems()).singleElement().satisfies(item -> {
            assertThat(item.getRequestId()).isEqualTo(id);
            assertThat(item.getPolicyId()).isEqualTo("gateway.jwt");
            assertThat(item.getDecision()).isEqualTo(GatewayDecision.DecisionEnum.BLOCKED);
            assertThat(item.getKind()).isEqualTo(GatewayDecision.KindEnum.SECURITY);
            assertThat(item.getReason()).isNotBlank();
            assertThat(item.getShopStatus()).isNull();
        });
        var next = UUID.randomUUID();
        assertStatus(runtime("PUT", next.toString(), setup("VULNERABLE"), TOKEN), 201, "PREPARED", 0);
        assertProblem(runtime("GET", path, null, TOKEN), 404, "NOT_FOUND");
        assertStatus(runtime("POST", next + "/close", null, TOKEN), 200, "CLOSED", 0);
        assertThat(codec.read(runtime("GET", next + "/decisions", null, TOKEN).body(),
                GatewayDecisionPage.class).getItems()).isEmpty();
    }

    @Test
    void distinguishesTechnicalRejectionFromAnUnconfirmedUpstreamResponse() throws Exception {
        assertStatus(runtime("PUT", runId.toString(), setup("VULNERABLE"), TOKEN), 201, "PREPARED", 0);
        assertStatus(runtime("POST", runId + "/open", null, TOKEN), 200, "OPEN", 0);
        UUID rejected = UUID.randomUUID();
        UUID unavailable = UUID.randomUUID();
        var large = request(mainPort, "/api/v1/products", rejected.toString())
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[1025])).build();
        assertThat(send(large).statusCode()).isEqualTo(413);
        var disconnected = request(mainPort, "/api/v1/disconnect", unavailable.toString()).GET().build();
        assertThat(send(disconnected).statusCode()).isEqualTo(502);
        assertStatus(runtime("POST", runId + "/close", null, TOKEN), 200, "CLOSED", 2);
        var page = new ContractJsonCodec().read(runtime("GET", runId + "/decisions", null, TOKEN).body(),
                GatewayDecisionPage.class);
        assertThat(page.getComplete()).isTrue();
        assertThat(page.getItems()).containsExactly(
                new GatewayDecision(rejected, GatewayDecision.DecisionEnum.BLOCKED).policyId("gateway.request-size")
                        .kind(GatewayDecision.KindEnum.TECHNICAL).reason("REQUEST_LIMIT_EXCEEDED"),
                new GatewayDecision(unavailable, GatewayDecision.DecisionEnum.UNKNOWN));
    }

    @Test
    void closeStopsAdmissionAndWaitsForAdmittedRequests() throws Exception {
        assertStatus(runtime("PUT", runId.toString(), setup("PROTECTED"), TOKEN), 201, "PREPARED", 0);
        assertStatus(runtime("POST", runId + "/open", null, TOKEN), 200, "OPEN", 0);
        RELEASE.set(new CountDownLatch(1));
        ENTERED.set(new CountDownLatch(1));
        CompletableFuture<HttpResponse<String>> slow = client.sendAsync(
                request(protectedPort(), "/api/v1/slow", UUID.randomUUID().toString()).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(ENTERED.get().await(3, TimeUnit.SECONDS)).isTrue();

        assertStatus(runtime("POST", runId + "/close", null, TOKEN), 202, "CLOSING", 0);
        assertProblem(business(protectedPort(), UUID.randomUUID().toString()), 503, "UNAVAILABLE");
        assertStatus(runtime("GET", runId.toString(), null, TOKEN), 200, "CLOSING", 0);

        RELEASE.get().countDown();
        assertThat(slow.get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertStatus(runtime("POST", runId + "/close", null, TOKEN), 200, "CLOSED", 1);
        assertThat(CALLS.get()).isEqualTo(1);
    }

    @Test
    void rejectsRequestsOutsideTheContract() throws Exception {
        assertProblem(runtime("PUT", runId.toString(),
                "{\"mode\":\"PROTECTED\",\"businessTimeBase\":\"2026-12-01T00:00:00Z\"}", TOKEN), 400, "INVALID_REQUEST");
        assertProblem(runtime("PUT", runId.toString(), setup("PROTECTED").replace("}", ",\"extra\":1}"), TOKEN),
                400, "INVALID_REQUEST");
        assertProblem(runtime("PUT", runId.toString(), setup("MIXED"), TOKEN), 400, "INVALID_REQUEST");
        assertProblem(runtime("PUT", "not-a-uuid", setup("PROTECTED"), TOKEN), 400, "INVALID_REQUEST");
        assertProblem(send(runtimeRequest("PUT", runId.toString(), setup("PROTECTED"), TOKEN)
                .setHeader("Content-Type", "text/plain").build()), 415, "INVALID_REQUEST");
        assertProblem(send(runtimeRequest("GET", runId.toString(), null, TOKEN)
                .setHeader("Accept", "text/plain").build()), 406, "INVALID_REQUEST");
        assertProblem(runtime("DELETE", runId.toString(), null, TOKEN), 405, "INVALID_REQUEST");
        assertProblem(runtime("GET", runId.toString(), null, TOKEN), 404, "NOT_FOUND");
        assertProblem(runtime("POST", runId + "/open", null, TOKEN), 404, "NOT_FOUND");
    }

    @Test
    void servesRuntimeOnBothListenersOnlyWithTheToken() throws Exception {
        assertStatus(send(runtimeRequest("PUT", runId.toString(), setup("VULNERABLE"), TOKEN, protectedPort())
                .build()), 201, "PREPARED", 0);
        assertStatus(send(runtimeRequest("GET", runId.toString(), null, TOKEN, mainPort).build()), 200, "PREPARED", 0);
        assertThat(CALLS.get()).isZero();
    }

    private HttpResponse<String> runtime(String method, String path, String body, String authorization)
            throws Exception {
        return send(runtimeRequest(method, path, body, authorization).build());
    }

    private HttpRequest.Builder runtimeRequest(String method, String path, String body, String authorization) {
        return runtimeRequest(method, path, body, authorization, mainPort);
    }

    private HttpRequest.Builder runtimeRequest(String method, String path, String body, String authorization,
                                               int port) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/v1/runs/" + path))
                .timeout(Duration.ofSeconds(5))
                .header("X-Request-Id", UUID.randomUUID().toString())
                .header("Accept", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        if (authorization != null) {
            builder.header("Authorization", authorization.startsWith("Bearer") || authorization.startsWith("Basic")
                    ? authorization : "Bearer " + authorization);
        }
        return builder;
    }

    private HttpResponse<String> business(int port, String requestId) throws Exception {
        return send(request(port, "/api/v1/products", requestId).GET().build());
    }

    private HttpRequest.Builder request(int port, String path, String requestId) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5)).header("X-Request-Id", requestId)
                .header("Authorization", "Bearer " + TestJwt.valid());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private int protectedPort() {
        return factory.getAdditionalConnectors().getFirst().getLocalPort();
    }

    private static String setup(String mode) {
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        return "{\"mode\":\"%s\",\"businessTimeBase\":\"%s\",\"deadlineAt\":\"%s\"}"
                .formatted(mode, now, now.plus(Duration.ofHours(1)));
    }

    private static JsonNode assertStatus(HttpResponse<String> response, int status, String state, int lastSequence) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith("application/json"));
        JsonNode body = JSON.readTree(response.body());
        assertThat(fieldNames(body)).isSubsetOf(Set.of("instanceId", "state", "lastSequence", "error"))
                .contains("instanceId", "state", "lastSequence");
        assertThat(UUID.fromString(body.get("instanceId").asString())).isNotNull();
        assertThat(body.get("state").asString()).isEqualTo(state);
        assertThat(body.get("lastSequence").asInt()).isEqualTo(lastSequence);
        return body;
    }

    private static void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith("application/problem+json"));
        JsonNode problem = JSON.readTree(response.body());
        assertThat(problem.get("code").asString()).isEqualTo(code);
        assertThat(problem.get("status").asInt()).isEqualTo(status);
        assertThat(problem.get("requestId").asString())
                .isEqualTo(response.headers().firstValue("X-Request-Id").orElseThrow());
    }

    private static Set<String> fieldNames(JsonNode node) {
        var names = new java.util.HashSet<String>();
        node.propertyNames().forEach(names::add);
        return names;
    }

    private static void assertDecision(String requestId, String decision, String reason) throws IOException {
        var logger = (Logger) LoggerFactory.getLogger("lab.decision");
        var file = Path.of(((FileAppender<?>) logger.getAppender("DECISIONS")).getFile());
        var entries = Files.readAllLines(file).stream().map(JSON::readTree)
                .filter(entry -> requestId.equals(entry.get("requestId").asString())
                        && "gateway.runtime".equals(entry.get("policyId").asString()))
                .toList();
        assertThat(entries).hasSize(1);
        assertThat(entries.getFirst().get("decision").asString()).isEqualTo(decision);
        assertThat(entries.getFirst().get("reason").asString()).isEqualTo(reason);
    }

    private static HttpServer startUpstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(EXECUTOR);
            server.createContext("/", exchange -> {
                CALLS.incrementAndGet();
                try (exchange) {
                    String path = exchange.getRequestURI().getPath();
                    if (path.endsWith("/disconnect")) {
                        return;
                    }
                    if (path.endsWith("/slow")) {
                        ENTERED.get().countDown();
                        try {
                            RELEASE.get().await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    byte[] body = "[]".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(path.endsWith("/cart") ? 401 : 200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }
}
