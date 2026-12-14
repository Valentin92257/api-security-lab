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
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("vulnerable")
class VulnerableLoginNoRateLimitIntegrationTest extends PostgreSQLIntegrationTest {

    private static final String BASE_PATH = "/api/v1";
    private static final String WRONG_PASSWORD = "wrong-password";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper jsonMapper;

    private HttpClient client;

    @BeforeEach
    void setUp() {
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        client.close();
    }

    @Test
    @DisplayName("Vulnerable Shop не ограничивает попытки входа с одного IP")
    void manyFailedLoginsAreNotRateLimited() throws Exception {
        String login = uniqueLogin();

        for (int i = 0; i < 25; ++i) {
            HttpResponse<String> response = login(login);

            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("Retry-After")).isEmpty();
        }
    }

    private HttpResponse<String> login(String login) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + BASE_PATH + "/auth/login"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", UUID.randomUUID().toString())
                .header("X-Forwarded-For", "203.0.113.250")
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonMapper.writeValueAsString(Map.of("login", login, "password", WRONG_PASSWORD))))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String uniqueLogin() {
        return "ghost" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
