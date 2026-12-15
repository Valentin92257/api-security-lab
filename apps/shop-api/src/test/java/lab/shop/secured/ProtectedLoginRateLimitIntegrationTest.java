package lab.shop.secured;

import lab.shop.PostgreSQLIntegrationTest;
import lab.shop.api.security.AdjustableLimiterClockConfig;
import lab.shop.api.security.AdjustableLimiterClockConfig.MutableClock;
import lab.shop.application.ShopMode;
import lab.shop.logging.DetectorLogShipper;
import lab.shop.runtime.RuntimeStateManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.login-limiter.max-keys=16")
@ActiveProfiles("protected")
@Import(AdjustableLimiterClockConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ProtectedLoginRateLimitIntegrationTest extends PostgreSQLIntegrationTest {

    private static final String BASE_PATH = "/api/v1";
    private static final String CORRECT_PASSWORD = "correct-password-123";
    private static final String WRONG_PASSWORD = "wrong-password";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private RuntimeStateManager runtimeStateManager;

    @Autowired
    private MutableClock clock;

    @MockitoBean
    private DetectorLogShipper detectorLogShipper;

    private HttpClient client;
    private UUID currentRunId;
    private final List<Long> createdUserIds = new ArrayList<>();
    private final AtomicInteger ipCounter = new AtomicInteger();

    @BeforeEach
    void setUp() {
        client = HttpClient.newHttpClient();
        when(detectorLogShipper.enqueue(any(), any(), any())).thenAnswer(invocation -> {
            UUID runId = invocation.getArgument(0);
            DetectorLogShipper.DeliveryListener listener = invocation.getArgument(2);
            listener.onDelivered(runId, 1);
            return true;
        });
        openNewRun();
    }

    @AfterEach
    void tearDown() {
        closeCurrentRun();
        client.close();
        for (Long userId : createdUserIds) {
            adminJdbc.sql("DELETE FROM carts WHERE user_id = :id").param("id", userId).update();
            adminJdbc.sql("DELETE FROM users WHERE id = :id").param("id", userId).update();
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("Третья ошибка аккаунта включает backoff, следующий вход получает 429 и Retry-After")
    void accountBackoffAfterThreeFailures() throws Exception {
        String login = uniqueLogin();

        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);

        HttpResponse<String> blocked = login(login, nextIp());

        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.headers().firstValue("Retry-After")).hasValueSatisfying(value ->
                assertThat(Long.parseLong(value)).isEqualTo(2L));
        JsonNode problem = jsonMapper.readTree(blocked.body());
        assertThat(problem.get("code").asString()).isEqualTo("RATE_LIMITED");
    }

    @Test
    @DisplayName("После истечения backoff аккаунта вход снова проверяется обычным образом")
    void accountBackoffExpires() throws Exception {
        String login = uniqueLogin();
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(429);

        clock.advance(Duration.ofSeconds(2));

        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
    }

    @Test
    @DisplayName("Восемь ошибок с одного IP включают backoff IP для новых логинов")
    void ipBackoffAfterEightFailures() throws Exception {
        String clientIp = nextIp();
        for (int i = 0; i < 8; ++i) {
            assertThat(login(uniqueLogin(), clientIp).statusCode()).isEqualTo(401);
        }

        HttpResponse<String> blocked = login(uniqueLogin(), clientIp);

        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.headers().firstValue("Retry-After")).hasValueSatisfying(value ->
                assertThat(Long.parseLong(value)).isEqualTo(2L));
    }

    @Test
    @DisplayName("Подготовка нового прогона сбрасывает backoff аккаунта")
    void newRunResetsBackoff() throws Exception {
        String login = uniqueLogin();
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
        assertThat(login(login, nextIp()).statusCode()).isEqualTo(429);

        closeCurrentRun();
        openNewRun();

        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
    }

    @Test
    @DisplayName("CS-01 (benign-контроль): легитимный пользователь входит после 2 ошибок, а 3 ошибки включают backoff как для отсутствующего аккаунта")
    void benignUserSucceedsAfterFewMistakesAndSharesLimitWithUnknownAccounts() throws Exception {
        String aliceLogin = uniqueLogin();
        String bobLogin = uniqueLogin();
        long aliceId = register(aliceLogin);
        register(bobLogin);
        String sharedIp = nextIp();

        // 2 ошибочные попытки не блокируют последующий корректный вход и доступ к профилю
        assertThat(login(aliceLogin, WRONG_PASSWORD, sharedIp).statusCode()).isEqualTo(401);
        assertThat(login(aliceLogin, WRONG_PASSWORD, sharedIp).statusCode()).isEqualTo(401);
        HttpResponse<String> benignSuccess = login(aliceLogin, CORRECT_PASSWORD, sharedIp);
        assertThat(benignSuccess.statusCode()).isEqualTo(200);
        String token = jsonMapper.readTree(benignSuccess.body()).get("accessToken").asString();
        assertThat(getProfile(aliceId, token).statusCode()).isEqualTo(200);

        // После восстановления token bucket 3 ошибки существующего аккаунта включают тот же backoff (2 с)
        clock.advance(Duration.ofMinutes(1));
        assertThat(login(aliceLogin, WRONG_PASSWORD, sharedIp).statusCode()).isEqualTo(401);
        assertThat(login(aliceLogin, WRONG_PASSWORD, sharedIp).statusCode()).isEqualTo(401);
        assertThat(login(aliceLogin, WRONG_PASSWORD, sharedIp).statusCode()).isEqualTo(401);

        HttpResponse<String> blocked = login(aliceLogin, CORRECT_PASSWORD, sharedIp);
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.headers().firstValue("Retry-After")).hasValueSatisfying(value ->
                assertThat(Long.parseLong(value)).isEqualTo(2L));

        // Другой пользователь с того же IP не заблокирован, пока не превышен порог IP
        assertThat(login(bobLogin, CORRECT_PASSWORD, sharedIp).statusCode()).isEqualTo(200);

        // По истечении backoff первый пользователь снова успешно входит
        clock.advance(Duration.ofSeconds(2));
        assertThat(login(aliceLogin, CORRECT_PASSWORD, sharedIp).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("Переполнение maxKeys по HTTP возвращает 503 UNAVAILABLE и переводит прогон в ERROR")
    void keyBudgetOverflowReturns503AndTransitionsRunToError() throws Exception {
        // 8 запросов с уникальными IP и логинами занимают весь бюджет из 16 ключей (8 IP + 8 аккаунтов)
        for (int i = 0; i < 8; ++i) {
            assertThat(login(uniqueLogin(), nextIp()).statusCode()).isEqualTo(401);
        }

        HttpResponse<String> overflow = login(uniqueLogin(), nextIp());
        assertThat(overflow.statusCode()).isEqualTo(503);
        JsonNode problem = jsonMapper.readTree(overflow.body());
        assertThat(problem.get("code").asString()).isEqualTo("UNAVAILABLE");

        RuntimeStateManager.StatusSnapshot status = runtimeStateManager.getStatus(currentRunId);
        assertThat(status.state()).isEqualTo(RuntimeStateManager.State.ERROR);
        assertThat(status.error()).isNotBlank();

        // После перехода прогона в ERROR admission закрыт для следующих запросов
        assertThat(login(uniqueLogin(), nextIp()).statusCode()).isEqualTo(503);
    }

    private void openNewRun() {
        UUID runId = UUID.randomUUID();
        Instant now = clock.instant();
        runtimeStateManager.prepare(runId,
                new RuntimeStateManager.RunContext(ShopMode.PROTECTED, now, now.plusSeconds(3600)));
        runtimeStateManager.open(runId);
        currentRunId = runId;
    }

    private void closeCurrentRun() {
        if (currentRunId != null) {
            runtimeStateManager.close(currentRunId);
            currentRunId = null;
        }
    }

    private long register(String login) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + BASE_PATH + "/auth/register"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(Map.of(
                        "login", login,
                        "password", CORRECT_PASSWORD,
                        "name", "Benign User",
                        "email", login + "@example.com"))))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("register: %s", response.body()).isEqualTo(201);
        long userId = jsonMapper.readTree(response.body()).get("id").asLong();
        createdUserIds.add(userId);
        return userId;
    }

    private HttpResponse<String> getProfile(long userId, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + BASE_PATH + "/users/" + userId))
                .timeout(Duration.ofSeconds(5))
                .header("X-Request-Id", UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> login(String login, String clientIp) throws Exception {
        return login(login, WRONG_PASSWORD, clientIp);
    }

    private HttpResponse<String> login(String login, String password, String clientIp) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + BASE_PATH + "/auth/login"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", UUID.randomUUID().toString())
                .header("X-Forwarded-For", clientIp)
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonMapper.writeValueAsString(Map.of("login", login, "password", password))))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String nextIp() {
        int index = ipCounter.incrementAndGet();
        return "203.0.113." + (index % 250 + 1);
    }

    private String uniqueLogin() {
        return "ghost" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
