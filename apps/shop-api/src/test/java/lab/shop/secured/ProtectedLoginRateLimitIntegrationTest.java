package lab.shop.secured;

import lab.shop.PostgreSQLIntegrationTest;
import lab.shop.api.security.AdjustableLimiterClockConfig;
import lab.shop.api.security.AdjustableLimiterClockConfig.MutableClock;
import lab.shop.runtime.RunLifecycleListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("protected")
@Import(AdjustableLimiterClockConfig.class)
class ProtectedLoginRateLimitIntegrationTest extends PostgreSQLIntegrationTest {

    private static final String BASE_PATH = "/api/v1";
    private static final String WRONG_PASSWORD = "wrong-password";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private RunLifecycleListener runLifecycleListener;

    @Autowired
    private MutableClock clock;

    private HttpClient client;
    private final AtomicInteger ipCounter = new AtomicInteger();

    @BeforeEach
    void setUp() {
        client = HttpClient.newHttpClient();
        runLifecycleListener.onRunPrepared(UUID.randomUUID());
    }

    @AfterEach
    void tearDown() {
        client.close();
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

        runLifecycleListener.onRunPrepared(UUID.randomUUID());

        assertThat(login(login, nextIp()).statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> login(String login, String clientIp) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + BASE_PATH + "/auth/login"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", UUID.randomUUID().toString())
                .header("X-Forwarded-For", clientIp)
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonMapper.writeValueAsString(Map.of("login", login, "password", WRONG_PASSWORD))))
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
