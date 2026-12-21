package lab.gateway.detector;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.sun.net.httpserver.HttpServer;
import lab.gateway.jwt.TestJwt;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
                "lab.gateway.runtime.close-wait-timeout=2s"})
class DetectorDeliveryTest {
    private static final String RUNTIME_TOKEN = "test-gateway-runtime-token-0123456789";
    private static final String DETECTOR_TOKEN = "test-gateway-detector-token-0123456789";
    private static final byte[] RESPONSE = "{\"id\":7}".getBytes(StandardCharsets.UTF_8);
    private static final JsonMapper JSON = new JsonMapper();
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static final HttpServer SHOP = startShop();
    private static final FakeDetector DETECTOR = new FakeDetector();

    @LocalServerPort
    private int mainPort;

    @Autowired
    private TomcatServletWebServerFactory factory;

    private final BlockingQueue<ILoggingEvent> shipperLogs = new LinkedBlockingQueue<>();
    private final Logger shipperLogger = (Logger) LoggerFactory.getLogger("lab.detector.shipper");
    private AppenderBase<ILoggingEvent> appender;
    private HttpClient client;
    private UUID runId;

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        String shop = "http://127.0.0.1:" + SHOP.getAddress().getPort();
        registry.add("lab.gateway.proxy.vulnerable-upstream", () -> shop);
        registry.add("lab.gateway.proxy.protected-upstream", () -> shop);
        registry.add("lab.gateway.detector.url", DETECTOR::url);
    }

    @BeforeEach
    void prepare() throws Exception {
        DETECTOR.reset();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        runId = UUID.randomUUID();
        appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                event.prepareForDeferredProcessing();
                shipperLogs.add(event);
            }
        };
        appender.start();
        shipperLogger.addAppender(appender);
        assertThat(runtime("PUT", "", "{\"mode\":\"PROTECTED\",\"businessTimeBase\":\"2026-12-07T10:00:00Z\","
                + "\"deadlineAt\":\"2026-12-07T11:00:00Z\"}").statusCode()).isEqualTo(201);
        assertThat(runtime("POST", "/open", null).statusCode()).isEqualTo(200);
    }

    @AfterEach
    void cleanup() throws Exception {
        runtime("POST", "/close", null);
        shipperLogger.detachAppender(appender);
        appender.stop();
        client.close();
    }

    @AfterAll
    static void stop() {
        SHOP.stop(0);
        DETECTOR.close();
        EXECUTOR.close();
    }

    @Test
    void deliversOneRecordPerAdmittedRequestBeforeClosing() throws Exception {
        String proxied = UUID.randomUUID().toString();
        byte[] body = "{\"quantity\":2}".getBytes(StandardCharsets.UTF_8);
        String token = TestJwt.valid();
        var ok = send(request(protectedPort(), "/api/v1/cart/items/5?token=query-secret&q=1", proxied)
                .header("Authorization", "Bearer " + token)
                .header("X-Forwarded-For", "198.51.100.7")
                .header("User-Agent", "lab-runner/1.0")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body)).build());
        assertThat(ok.statusCode()).isEqualTo(201);

        String rejected = UUID.randomUUID().toString();
        var unauthorized = send(request(protectedPort(), "/api/v1/cart", rejected).GET().build());
        assertThat(unauthorized.statusCode()).isEqualTo(401);

        var invalidId = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + protectedPort() + "/api/v1/cart"))
                .header("X-Request-Id", "not-a-uuid").GET().build());
        assertThat(invalidId.statusCode()).isEqualTo(400);
        String generated = invalidId.headers().firstValue("X-Request-Id").orElseThrow();

        assertThat(send(request(mainPort, "/api/v1/cart", UUID.randomUUID().toString()).GET().build())
                .statusCode()).isEqualTo(503);

        JsonNode closed = JSON.readTree(runtime("POST", "/close", null).body());
        assertThat(closed.get("state").asString()).isEqualTo("CLOSED");
        assertThat(closed.get("lastSequence").asInt()).isEqualTo(3);

        List<JsonNode> entries = entries();
        assertThat(entries).extracting(entry -> entry.get("sequence").asInt()).containsExactlyInAnyOrder(1, 2, 3);
        JsonNode first = byRequest(entries, proxied);
        assertThat(first.get("status").asInt()).isEqualTo(201);
        assertThat(first.get("method").asString()).isEqualTo("PUT");
        assertThat(first.get("path").asString()).isEqualTo("/api/v1/cart/items/5?token=***&q=1");
        assertThat(first.get("route").isNull()).isTrue();
        assertThat(first.get("user").isNull()).isTrue();
        assertThat(first.get("remote_addr").asString()).isEqualTo("198.51.100.7");
        assertThat(first.get("user_agent").asString()).isEqualTo("lab-runner/1.0");
        assertThat(first.get("bytes").asLong()).isEqualTo(RESPONSE.length);
        assertThat(first.get("req_hash").asString()).isEqualTo(sha256(
                "PUT\n/api/v1/cart/items/5?token=query-secret&q=1\n", body));
        JsonNode denied = byRequest(entries, rejected);
        assertThat(denied.get("status").asInt()).isEqualTo(401);
        assertThat(denied.get("req_hash").isNull()).isTrue();
        assertThat(denied.get("bytes").asLong()).isPositive();
        assertThat(byRequest(entries, generated).get("status").asInt()).isEqualTo(400);

        assertThat(DETECTOR.received()).allSatisfy(batch -> {
            assertThat(batch.method()).isEqualTo("POST");
            assertThat(batch.path()).isEqualTo("/internal/v1/runs/" + runId + "/log-batches");
            assertThat(batch.authorization()).isEqualTo("Bearer " + DETECTOR_TOKEN);
            assertThat(JSON.readTree(batch.body()).get("producer").asString()).isEqualTo("GATEWAY");
            assertThat(batch.body()).doesNotContain("query-secret", token, RUNTIME_TOKEN, "policyId", "gateway.jwt",
                    "gatewayDecisions", "MISSING_TOKEN");
        });
    }

    @Test
    void retriesTransientDetectorFailures() throws Exception {
        DETECTOR.respond(503);
        assertThat(business().statusCode()).isEqualTo(201);
        JsonNode closed = JSON.readTree(runtime("POST", "/close", null).body());
        assertThat(closed.get("state").asString()).isEqualTo("CLOSED");
        assertThat(closed.get("lastSequence").asInt()).isEqualTo(1);
        assertThat(DETECTOR.received()).hasSize(2);
    }

    @Test
    void reportsRejectedDeliveryAsRunError() throws Exception {
        DETECTOR.respond(409);
        assertThat(business().statusCode()).isEqualTo(201);
        JsonNode status = JSON.readTree(runtime("POST", "/close", null).body());
        assertThat(status.get("state").asString()).isEqualTo("ERROR");
        assertThat(status.get("error").asString()).isEqualTo("Detector delivery failed: HTTP 409");
        assertThat(JSON.readTree(runtime("GET", "", null).body()).get("state").asString()).isEqualTo("ERROR");
        assertThat(DETECTOR.received()).hasSize(1);

        ILoggingEvent event = shipperLogs.poll(2, TimeUnit.SECONDS);
        assertThat(event).isNotNull();
        assertThat(event.getMessage()).isEqualTo("detector_delivery_failed");
        assertThat(event.getKeyValuePairs()).anySatisfy(pair -> {
            assertThat(pair.key).isEqualTo("runId");
            assertThat(pair.value).isEqualTo(runId);
        }).anySatisfy(pair -> {
            assertThat(pair.key).isEqualTo("failure");
            assertThat(pair.value).isEqualTo("HTTP 409");
        });
        assertThat(business().statusCode()).isEqualTo(503);
    }

    @Test
    void reportsUnavailableDetectorAsRunErrorAfterRetries() throws Exception {
        DETECTOR.respond(503, 503);
        assertThat(business().statusCode()).isEqualTo(201);
        JsonNode status = JSON.readTree(runtime("POST", "/close", null).body());
        assertThat(status.get("state").asString()).isEqualTo("ERROR");
        assertThat(status.get("error").asString()).isEqualTo("Detector delivery failed: HTTP 503");
        assertThat(DETECTOR.received()).hasSize(2);
        var decisions = runtime("GET", "/decisions", null);
        assertThat(decisions.statusCode()).isEqualTo(200);
        JsonNode snapshot = JSON.readTree(decisions.body());
        assertThat(snapshot.get("complete").asBoolean()).isTrue();
        assertThat(snapshot.get("items").size()).isEqualTo(1);
        var item = snapshot.get("items").get(0);
        assertThat(item.get("decision").asString()).isEqualTo("FORWARDED");
        assertThat(item.get("shopStatus").asInt()).isEqualTo(201);
        assertThat(item.has("policyId")).isFalse();
    }

    private HttpResponse<String> business() throws Exception {
        return send(request(protectedPort(), "/api/v1/cart", UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + TestJwt.valid()).GET().build());
    }

    private List<JsonNode> entries() {
        var entries = new ArrayList<JsonNode>();
        DETECTOR.received().forEach(batch -> JSON.readTree(batch.body()).get("entries").forEach(entries::add));
        return entries;
    }

    private static JsonNode byRequest(List<JsonNode> entries, String requestId) {
        return entries.stream().filter(entry -> requestId.equals(entry.get("requestId").asString()))
                .findFirst().orElseThrow();
    }

    private HttpResponse<String> runtime(String method, String suffix, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + mainPort + "/internal/v1/runs/"
                        + runId + suffix))
                .header("Authorization", "Bearer " + RUNTIME_TOKEN)
                .header("Accept", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return send(builder.build());
    }

    private HttpRequest.Builder request(int port, String path, String requestId) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5)).header("X-Request-Id", requestId);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private int protectedPort() {
        return factory.getAdditionalConnectors().getFirst().getLocalPort();
    }

    private static String sha256(String head, byte[] body) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        digest.update(head.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest(body));
    }

    private static HttpServer startShop() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(EXECUTOR);
            server.createContext("/", exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(201, RESPONSE.length);
                    exchange.getResponseBody().write(RESPONSE);
                }
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }
}
