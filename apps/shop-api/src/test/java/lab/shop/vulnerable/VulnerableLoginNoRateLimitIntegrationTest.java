package lab.shop.vulnerable;

import lab.shop.PostgreSQLIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("vulnerable")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class VulnerableLoginNoRateLimitIntegrationTest extends PostgreSQLIntegrationTest {

    private static final String BASE_PATH = "/api/v1";
    private static final String CORRECT_PASSWORD = "password123";
    private static final String WRONG_PASSWORD = "wrong-password";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper jsonMapper;

    private HttpClient client;
    private final List<Long> createdUserIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        client.close();
        for (Long userId : createdUserIds) {
            adminJdbc.sql("DELETE FROM carts WHERE user_id = :id").param("id", userId).update();
            adminJdbc.sql("DELETE FROM users WHERE id = :id").param("id", userId).update();
        }
        createdUserIds.clear();
    }

    @Test
    @DisplayName("CS-01: Vulnerable Shop не ограничивает серию неудачных входов и после неё выдаёт токен к профилю жертвы")
    void manyFailedLoginsAreNotRateLimited() throws Exception {
        String login = uniqueLogin();
        long victimId = registerVictim(login);

        for (int i = 0; i < 25; ++i) {
            HttpResponse<String> response = login(login, WRONG_PASSWORD);

            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("Retry-After")).isEmpty();
        }

        HttpResponse<String> success = login(login, CORRECT_PASSWORD);
        assertThat(success.statusCode()).isEqualTo(200);
        String token = jsonMapper.readTree(success.body()).get("accessToken").asString();

        HttpResponse<String> profile = getProfile(victimId, token);
        assertThat(profile.statusCode()).isEqualTo(200);
        JsonNode body = jsonMapper.readTree(profile.body());
        assertThat(body.get("id").asLong()).isEqualTo(victimId);
        assertThat(body.get("login").asString()).isEqualTo(login);
    }

    private long registerVictim(String login) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + BASE_PATH + "/auth/register"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(Map.of(
                        "login", login,
                        "password", CORRECT_PASSWORD,
                        "name", "Victim User",
                        "email", login + "@example.com"))))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("register: %s", response.body()).isEqualTo(201);
        long userId = jsonMapper.readTree(response.body()).get("id").asLong();
        createdUserIds.add(userId);
        return userId;
    }

    private HttpResponse<String> login(String login, String password) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + BASE_PATH + "/auth/login"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", UUID.randomUUID().toString())
                .header("X-Forwarded-For", "203.0.113.250")
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonMapper.writeValueAsString(Map.of("login", login, "password", password))))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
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

    private String uniqueLogin() {
        return "ghost" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
