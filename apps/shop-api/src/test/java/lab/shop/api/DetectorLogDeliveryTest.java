package lab.shop.api;

import com.sun.net.httpserver.HttpServer;
import lab.contracts.common.model.Problem;
import lab.contracts.detector.model.AccessLog;
import lab.contracts.detector.model.LogBatch;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.contracts.shop.model.LineItem;
import lab.contracts.shop.model.LoginRequest;
import lab.contracts.shop.model.Order;
import lab.shop.api.exception.UnauthorizedException;
import lab.shop.api.security.JwtService;
import lab.shop.application.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ActiveProfiles("protected")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DetectorLogDeliveryTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final String RUNTIME_TOKEN = "test-runtime-service-token-0123456789";
    private static final String DETECTOR_SHOP_TOKEN = "test-detector-shop-token-0123456789";
    private static final String SAMPLE_JWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.forged-signature-value";
    private static final ContractJsonCodec DETECTOR_CODEC = new ContractJsonCodec();

    private static final Object SERVER_LOCK = new Object();
    private static HttpServer detectorServer;
    private static final Map<UUID, List<AccessLog>> SAVED_LOGS = new ConcurrentHashMap<>();
    private static final Set<UUID> CONFLICT_RUNS = ConcurrentHashMap.newKeySet();

    private static int startDetectorServer() {
        synchronized (SERVER_LOCK) {
            if (detectorServer != null) {
                return detectorServer.getAddress().getPort();
            }
            SAVED_LOGS.clear();
            CONFLICT_RUNS.clear();
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/internal/v1/runs/", exchange -> {
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    String path = exchange.getRequestURI().getPath();
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    if (!("Bearer " + DETECTOR_SHOP_TOKEN).equals(auth)) {
                        exchange.sendResponseHeaders(401, -1);
                        exchange.close();
                        return;
                    }
                    if (!"POST".equals(exchange.getRequestMethod()) || !path.endsWith("/log-batches")) {
                        exchange.sendResponseHeaders(404, -1);
                        exchange.close();
                        return;
                    }
                    String runIdPart = path.substring("/internal/v1/runs/".length(), path.length() - "/log-batches".length());
                    UUID runId = UUID.fromString(runIdPart);
                    if (CONFLICT_RUNS.contains(runId)) {
                        exchange.sendResponseHeaders(409, -1);
                        exchange.close();
                        return;
                    }
                    LogBatch batch = DETECTOR_CODEC.read(body, LogBatch.class);
                    if (batch.getProducer() != LogBatch.ProducerEnum.SHOP) {
                        exchange.sendResponseHeaders(403, -1);
                        exchange.close();
                        return;
                    }
                    SAVED_LOGS.computeIfAbsent(runId, _ -> Collections.synchronizedList(new ArrayList<>()))
                            .addAll(batch.getEntries());
                    exchange.sendResponseHeaders(204, -1);
                    exchange.close();
                });
                server.start();
                detectorServer = server;
                return server.getAddress().getPort();
            } catch (IOException e) {
                throw new IllegalStateException("Не удалось запустить локальный mock Detector", e);
            }
        }
    }

    private static void stopDetectorServer() {
        synchronized (SERVER_LOCK) {
            if (detectorServer != null) {
                detectorServer.stop(0);
                detectorServer = null;
            }
            SAVED_LOGS.clear();
            CONFLICT_RUNS.clear();
        }
    }

    @DynamicPropertySource
    static void detectorProperties(DynamicPropertyRegistry registry) {
        int serverPort = startDetectorServer();
        registry.add("app.detector.url", () -> "http://127.0.0.1:" + serverPort);
        registry.add("app.detector.max-retries", () -> "1");
        registry.add("app.detector.retry-initial-delay", () -> "10ms");
        registry.add("app.detector.retry-max-delay", () -> "20ms");
        registry.add("app.runtime.require-open-run", () -> "true");
    }

    @LocalServerPort
    private int port;

    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private UserService userService;
    @MockitoBean
    private ProductService productService;
    @MockitoBean
    private CartService cartService;
    @MockitoBean
    private OrderService orderService;

    @Autowired
    private JwtService jwtService;
    @Autowired
    private ContractJsonCodec codec;

    private HttpClient client;

    protected RunSetup.ModeEnum mode() {
        return RunSetup.ModeEnum.PROTECTED;
    }

    @BeforeAll
    void openClient() {
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    void tearDown() {
        try {
            if (client != null) {
                client.close();
            }
        } finally {
            stopDetectorServer();
        }
    }

    @Test
    @DisplayName("Отправляет итоговые замаскированные AccessLog в Detector с тем же requestId и закрывает прогон")
    void deliversMaskedAccessLogsWithMatchingRequestIdAndClosesRun() throws Exception {
        // До открытия прогона бизнес-запросы отклоняются с 503 UNAVAILABLE.
        HttpResponse<String> beforeOpen = client.send(
                shopRequest("/api/v1/products", UUID.randomUUID().toString(), null).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(beforeOpen.statusCode()).isEqualTo(503);
        assertThat(codec.read(beforeOpen.body(), Problem.class).getCode()).isEqualTo(Problem.CodeEnum.UNAVAILABLE);

        UUID runId = UUID.randomUUID();
        prepareAndOpen(runId);

        // 1. Неаутентифицированный login -> 401; пароль не должен попасть в запись, req_hash считается по телу.
        when(authService.login(any(LoginRequest.class), anyString(), any()))
                .thenThrow(new UnauthorizedException("Неверный логин или пароль"));
        UUID loginRequestId = UUID.randomUUID();
        String loginBody = "{\"login\":\"alice\",\"password\":\"super-secret-password\"}";
        HttpResponse<String> loginResponse = client.send(
                shopRequest("/api/v1/auth/login", loginRequestId.toString(), null)
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .header("X-Forwarded-For", "198.51.100.7")
                        .POST(HttpRequest.BodyPublishers.ofString(loginBody))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(loginResponse.statusCode()).isEqualTo(401);

        // 2. Аутентифицированный GET /orders/{orderId} с секретами в query и User-Agent:
        // в protected неизвестные query отклоняются с 400, в vulnerable возвращается 200; секреты маскируются в обоих режимах.
        int expectedOrderStatus = mode() == RunSetup.ModeEnum.PROTECTED ? 400 : 200;
        long userId = 7L;
        long orderId = 50L;
        String userJwt = jwtService.issue(userId);
        when(orderService.getOrder(orderId)).thenReturn(sampleOrder(orderId, userId));
        UUID orderRequestId = UUID.randomUUID();
        HttpResponse<String> orderResponse = client.send(
                shopRequest("/api/v1/orders/" + orderId + "?password=query-secret&token=" + SAMPLE_JWT,
                        orderRequestId.toString(), userJwt)
                        .header("User-Agent", "lab-runner/1.0 Bearer ua-secret-token")
                        .header("X-Forwarded-For", "198.51.100.9")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(orderResponse.statusCode()).isEqualTo(expectedOrderStatus);

        // 3. Необработанное исключение -> 500; секрет из текста исключения не утекает.
        when(orderService.getOrder(999L)).thenThrow(new IllegalStateException("internal-db-secret"));
        UUID errorRequestId = UUID.randomUUID();
        HttpResponse<String> errorResponse = client.send(
                shopRequest("/api/v1/orders/999", errorRequestId.toString(), userJwt).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(errorResponse.statusCode()).isEqualTo(500);

        // 4. Запрос без X-Request-Id -> 400 с серверным UUID, который также попадает в Detector.
        HttpResponse<String> missingIdResponse = client.send(
                shopRequest("/api/v1/products", null, userJwt).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(missingIdResponse.statusCode()).isEqualTo(400);
        UUID generatedId = UUID.fromString(missingIdResponse.headers().firstValue("X-Request-Id").orElseThrow());

        // Закрываем прогон: CLOSED гарантирует доставку всех 4 записей в Detector.
        RuntimeStatus closed = closeRun(runId);
        assertThat(closed.getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSED);
        assertThat(closed.getLastSequence()).isEqualTo(4);

        List<AccessLog> entries = SAVED_LOGS.get(runId);
        assertThat(entries).isNotNull().hasSize(4);

        AccessLog loginLog = entries.getFirst();
        assertThat(loginLog.getSequence()).isEqualTo(1);
        assertThat(loginLog.getRequestId()).isEqualTo(loginRequestId);
        assertThat(loginLog.getRemoteAddr()).isEqualTo("198.51.100.7");
        assertThat(loginLog.getUser()).isNull();
        assertThat(loginLog.getMethod()).isEqualTo("POST");
        assertThat(loginLog.getPath()).isEqualTo("/api/v1/auth/login");
        assertThat(loginLog.getRoute()).isEqualTo("/api/v1/auth/login");
        assertThat(loginLog.getStatus()).isEqualTo(401);
        assertThat(loginLog.getBytes()).isPositive();
        assertThat(loginLog.getRequestTime()).isGreaterThanOrEqualTo(0.0);
        assertThat(loginLog.getReqHash()).isEqualTo(sha256("POST\n/api/v1/auth/login\n" + loginBody));

        AccessLog orderLog = entries.get(1);
        assertThat(orderLog.getSequence()).isEqualTo(2);
        assertThat(orderLog.getRequestId()).isEqualTo(orderRequestId);
        assertThat(orderLog.getRemoteAddr()).isEqualTo("198.51.100.9");
        assertThat(orderLog.getUser()).isEqualTo(userId);
        assertThat(orderLog.getMethod()).isEqualTo("GET");
        assertThat(orderLog.getPath()).isEqualTo("/api/v1/orders/50?password=***&token=***");
        assertThat(orderLog.getRoute()).isEqualTo("/api/v1/orders/{orderId}");
        assertThat(orderLog.getStatus()).isEqualTo(expectedOrderStatus);
        assertThat(orderLog.getBytes()).isEqualTo(orderResponse.body().getBytes(StandardCharsets.UTF_8).length);
        assertThat(orderLog.getUserAgent()).doesNotContain("ua-secret-token").contains("***");
        assertThat(orderLog.getReqHash()).isNotNull().hasSize(64);

        AccessLog failureLog = entries.get(2);
        assertThat(failureLog.getSequence()).isEqualTo(3);
        assertThat(failureLog.getRequestId()).isEqualTo(errorRequestId);
        assertThat(failureLog.getUser()).isEqualTo(userId);
        assertThat(failureLog.getStatus()).isEqualTo(500);
        assertThat(failureLog.getBytes()).isPositive();

        AccessLog invalidIdLog = entries.get(3);
        assertThat(invalidIdLog.getSequence()).isEqualTo(4);
        assertThat(invalidIdLog.getRequestId()).isEqualTo(generatedId);
        assertThat(invalidIdLog.getUser()).isNull();
        assertThat(invalidIdLog.getRoute()).isNull();
        assertThat(invalidIdLog.getStatus()).isEqualTo(400);
        assertThat(invalidIdLog.getBytes()).isPositive();

        // Ни одна сериализованная запись не содержит паролей, JWT или служебных токенов.
        String allSerialized = codec.writeAsString(new LogBatch(LogBatch.ProducerEnum.SHOP, entries));
        assertThat(allSerialized).doesNotContain(
                "super-secret-password",
                "query-secret",
                SAMPLE_JWT,
                userJwt,
                "ua-secret-token",
                "internal-db-secret",
                DETECTOR_SHOP_TOKEN,
                RUNTIME_TOKEN
        );

        // После CLOSED новые бизнес-запросы получают 503 и не отправляются в Detector.
        HttpResponse<String> afterClose = client.send(
                shopRequest("/api/v1/orders/" + orderId, UUID.randomUUID().toString(), userJwt).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(afterClose.statusCode()).isEqualTo(503);
        Problem problem = codec.read(afterClose.body(), Problem.class);
        assertThat(problem.getCode()).isEqualTo(Problem.CodeEnum.UNAVAILABLE);
        assertThat(SAVED_LOGS.get(runId)).hasSize(4);
    }

    @Test
    @DisplayName("Ошибка доставки в Detector не отменяет бизнес-ответ, но переводит прогон в ERROR")
    void detectorRejectionKeepsBusinessResponseAndMarksRunError() throws Exception {
        UUID runId = UUID.randomUUID();
        CONFLICT_RUNS.add(runId);
        prepareAndOpen(runId);

        long userId = 11L;
        long orderId = 77L;
        String userJwt = jwtService.issue(userId);
        when(orderService.getOrder(orderId)).thenReturn(sampleOrder(orderId, userId));

        HttpResponse<String> response = client.send(
                shopRequest("/api/v1/orders/" + orderId, UUID.randomUUID().toString(), userJwt).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);

        RuntimeStatus closed = closeRun(runId);
        assertThat(closed.getState()).isEqualTo(RuntimeStatus.StateEnum.ERROR);
        assertThat(closed.getError()).contains("409").doesNotContain(DETECTOR_SHOP_TOKEN, RUNTIME_TOKEN);
    }

    private void prepareAndOpen(UUID runId) throws Exception {
        RunSetup setup = new RunSetup(
                mode(),
                OffsetDateTime.ofInstant(T0, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(T0.plusSeconds(600), ZoneOffset.UTC)
        );
        HttpResponse<String> prepared = client.send(
                runtimeRequest("/internal/v1/runs/" + runId)
                        .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .PUT(HttpRequest.BodyPublishers.ofString(codec.writeAsString(setup)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(prepared.statusCode()).isEqualTo(201);

        HttpResponse<String> opened = client.send(
                runtimeRequest("/internal/v1/runs/" + runId + "/open")
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(opened.statusCode()).isEqualTo(200);
    }

    private RuntimeStatus closeRun(UUID runId) throws Exception {
        HttpResponse<String> closed = client.send(
                runtimeRequest("/internal/v1/runs/" + runId + "/close")
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(closed.statusCode()).isEqualTo(200);
        return codec.read(closed.body(), RuntimeStatus.class);
    }

    private HttpRequest.Builder runtimeRequest(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + RUNTIME_TOKEN);
    }

    private HttpRequest.Builder shopRequest(String path, String requestId, String jwt) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5));
        if (requestId != null) {
            builder.header("X-Request-Id", requestId);
        }
        if (jwt != null) {
            builder.header("Authorization", "Bearer " + jwt);
        }
        return builder;
    }

    private static Order sampleOrder(long orderId, long userId) {
        return new Order(
                orderId,
                userId,
                10L,
                1L,
                List.of(new LineItem(5L, "Лампа", 1, 1500, 1500L)),
                null,
                1500L,
                0L,
                1500L,
                Order.CurrencyEnum.RUB,
                T0.atOffset(ZoneOffset.UTC)
        );
    }

    private static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
