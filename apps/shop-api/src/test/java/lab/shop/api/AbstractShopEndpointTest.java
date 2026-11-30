package lab.shop.api;

import lab.shop.api.security.JwtService;
import lab.shop.application.service.AuthService;
import lab.shop.application.service.CartService;
import lab.shop.application.service.OrderService;
import lab.shop.application.service.ProductService;
import lab.shop.application.service.UserService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The same bean overrides let all endpoint tests share one Spring context per profile. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AbstractShopEndpointTest {

    @LocalServerPort
    private int port;

    @MockitoBean
    protected AuthService authService;
    @MockitoBean
    protected UserService userService;
    @MockitoBean
    protected ProductService productService;
    @MockitoBean
    protected CartService cartService;
    @MockitoBean
    protected OrderService orderService;

    @Autowired
    private JwtService jwtService;
    @Autowired
    private JsonMapper jsonMapper;

    private HttpClient client;

    @BeforeAll
    void openClient() {
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    void closeClient() {
        client.close();
    }

    protected String tokenFor(long userId) {
        return jwtService.issue(userId);
    }

    protected HttpResponse<String> get(String path, String token) throws Exception {
        return send(request(path, token).GET());
    }

    protected HttpResponse<String> post(String path, Object body) throws Exception {
        return post(path, body, null, null);
    }

    protected HttpResponse<String> post(String path, Object body, String idempotencyKey, String token) throws Exception {
        HttpRequest.Builder request = request(path, token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body)));
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return send(request);
    }

    protected HttpResponse<String> put(String path, Object body, String token) throws Exception {
        return send(request(path, token)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body))));
    }

    protected HttpResponse<String> delete(String path, String token) throws Exception {
        return send(request(path, token).DELETE());
    }

    protected HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(5))
                .header("X-Request-Id", UUID.randomUUID().toString());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request;
    }

    protected HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected JsonNode assertJsonResponse(HttpResponse<String> response, int status, String responseName) {
        assertResponseHeaders(response, status, MediaType.APPLICATION_JSON);
        return ShopContractAssertions.assertBodyMatchesResponse(response.body(), responseName);
    }

    protected void assertProblem(HttpResponse<String> response, int status, String code) {
        assertResponseHeaders(response, status, MediaType.APPLICATION_PROBLEM_JSON);
        JsonNode problem = ShopContractAssertions.assertBodyMatchesResponse(response.body(), "Error");
        assertThat(problem.get("status").asInt()).isEqualTo(status);
        assertThat(problem.get("code").asString()).isEqualTo(code);
        assertThat(problem.get("requestId").asString())
                .isEqualTo(response.headers().firstValue("X-Request-Id").orElseThrow());
    }

    private void assertResponseHeaders(HttpResponse<String> response, int status, MediaType contentType) {
        assertThat(response.statusCode())
                .as("%s %s: %s", response.request().method(), response.request().uri(), response.body())
                .isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type"))
                .hasValueSatisfying(value -> assertThat(MediaType.parseMediaType(value).isCompatibleWith(contentType))
                        .as("Content-Type: %s", value).isTrue());
        assertThat(response.headers().allValues("X-Request-Id"))
                .containsExactly(response.request().headers().firstValue("X-Request-Id").orElseThrow());
    }

    protected static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
