package lab.shop.api;

import lab.shop.PostgreSQLIntegrationTest;
import lab.shop.api.security.AdjustableClockConfig;
import lab.shop.api.security.AdjustableClockConfig.AdjustableClock;
import lab.shop.api.security.JwtProperties;
import lab.shop.application.repository.CartRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AdjustableClockConfig.class)
public abstract class AuthFlowIntegrationTest extends PostgreSQLIntegrationTest {

    private static final String BASE_PATH = "/api/v1";
    private static final String PASSWORD = "password123";

    @LocalServerPort
    private int port;

    @Autowired
    private AdjustableClock clock;

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JdbcClient jdbc;

    @MockitoSpyBean
    private CartRepository cartRepository;

    private HttpClient client;
    private static final AtomicInteger loginIpCounter = new AtomicInteger();

    protected abstract boolean isProtected();

    @BeforeEach
    void setUpClient() {
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        client.close();
        clock.reset();
    }

    @Test
    @DisplayName("Регистрация -> вход -> профиль: токен из login открывает собственный профиль")
    void registerLoginAndReadProfile() throws Exception {
        String login = uniqueLogin();
        String email = login + "@example.com";

        HttpResponse<String> registered = register(login, email);
        assertThat(registered.statusCode()).as("register: %s", registered.body()).isEqualTo(201);
        JsonNode user = json(registered);
        long id = user.get("id").asLong();
        assertThat(user.get("login").asString()).isEqualTo(login);
        assertThat(user.get("email").asString()).isEqualTo(email);
        assertThat(registered.body()).doesNotContainIgnoringCase("password");

        HttpResponse<String> loggedIn = login(login, PASSWORD);
        assertThat(loggedIn.statusCode()).as("login: %s", loggedIn.body()).isEqualTo(200);
        JsonNode tokenResult = json(loggedIn);
        assertThat(tokenResult.get("tokenType").asString()).isEqualTo("Bearer");
        assertThat(tokenResult.get("expiresIn").asLong()).isEqualTo(jwtProperties.ttl().toSeconds());
        String token = tokenResult.get("accessToken").asString();
        assertThat(token).isNotBlank();

        HttpResponse<String> profile = getProfile(id, token);
        assertThat(profile.statusCode()).as("profile: %s", profile.body()).isEqualTo(200);
        JsonNode body = json(profile);
        assertThat(body.get("id").asLong()).isEqualTo(id);
        assertThat(body.get("login").asString()).isEqualTo(login);
        assertThat(body.get("name").asString()).isEqualTo("Test User");
        assertThat(body.get("email").asString()).isEqualTo(email);
        assertThat(profile.body()).doesNotContainIgnoringCase("password");
    }

    @Test
    @DisplayName("Токен принимается до истечения срока и перестаёт приниматься после него")
    void tokenExpires() throws Exception {
        Account account = registerAndLogin();

        // середина срока жизни: токен ещё действителен
        clock.advance(jwtProperties.ttl().dividedBy(2));
        assertThat(getProfile(account.id(), account.token()).statusCode()).isEqualTo(200);

        // срок вышел (с запасом больше допуска по времени): 401, как у запроса без токена
        clock.advance(jwtProperties.ttl());
        HttpResponse<String> expired = getProfile(account.id(), account.token());
        assertThat(expired.statusCode()).isEqualTo(401);
        assertThat(expired.headers().firstValue("WWW-Authenticate")).contains("Bearer");
    }

    @Test
    @DisplayName("Повторная регистрация того же login/email: 409")
    void registerTwiceIsConflict() throws Exception {
        String login = uniqueLogin();
        String email = login + "@example.com";
        assertThat(register(login, email).statusCode()).isEqualTo(201);

        HttpResponse<String> again = register(login, email);

        assertThat(again.statusCode()).isEqualTo(409);
    }

    @Test
    @DisplayName("Чужой профиль возвращает 404 в protected и 200 с данными жертвы в vulnerable")
    void foreignProfileAccess() throws Exception {
        Account victim = registerAndLogin();
        Account attacker = registerAndLogin();

        HttpResponse<String> stolen = getProfile(victim.id(), attacker.token());

        if (isProtected()) {
            HttpResponse<String> missing = getProfile(victim.id() + 999_999L, attacker.token());
            assertThat(stolen.statusCode()).isEqualTo(404);
            assertThat(missing.statusCode()).isEqualTo(404);
            assertThat(json(stolen).get("code").asString()).isEqualTo("NOT_FOUND");
            assertThat(stolen.body()).doesNotContain(victim.login());
        } else {
            assertThat(stolen.statusCode()).isEqualTo(200);
            JsonNode body = json(stolen);
            assertThat(body.get("id").asLong()).isEqualTo(victim.id());
            assertThat(body.get("login").asString()).isEqualTo(victim.login());
            assertThat(body.get("email").asString()).isEqualTo(victim.login() + "@example.com");
        }
    }

    @Test
    @DisplayName("Неверный пароль: 401, токен не выдаётся")
    void wrongPasswordIsUnauthorized() throws Exception {
        String login = uniqueLogin();
        assertThat(register(login, login + "@example.com").statusCode()).isEqualTo(201);

        HttpResponse<String> response = login(login, "wrong-password-1");

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).doesNotContain("accessToken");
    }

    @Test
    @DisplayName("Регистрация атомарно создаёт пустую корзину с revision = 0")
    void registerCreatesEmptyCartWithRevisionZero() throws Exception {
        Account account = registerAndLogin();

        HttpResponse<String> cartResponse = client.send(
                request("/cart").header("Authorization", "Bearer " + account.token()).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(cartResponse.statusCode()).isEqualTo(200);
        JsonNode cart = json(cartResponse);
        assertThat(cart.get("userId").asLong()).isEqualTo(account.id());
        assertThat(cart.get("revision").asLong()).isZero();
        assertThat(cart.get("items").isEmpty()).isTrue();
        assertThat(cart.get("coupon").isNull()).isTrue();
        assertThat(cart.get("subtotal").asLong()).isZero();
        assertThat(cart.get("discount").asLong()).isZero();
        assertThat(cart.get("total").asLong()).isZero();
    }

    @Test
    @DisplayName("Конфликт регистрации 409 срабатывает после нормализации login и отдельно по email")
    void registerConflictAfterNormalizationAndByEmailOnly() throws Exception {
        String login = uniqueLogin();
        String email = login + "@example.com";
        assertThat(register(login, email).statusCode()).isEqualTo(201);

        HttpResponse<String> duplicateLoginAfterNormalize = register(
                "  " + login.toUpperCase() + "  ", uniqueLogin() + "@example.com");
        HttpResponse<String> duplicateEmailAfterNormalize = register(
                uniqueLogin(), "  " + email.toUpperCase() + "  ");

        assertThat(duplicateLoginAfterNormalize.statusCode()).isEqualTo(409);
        assertThat(duplicateEmailAfterNormalize.statusCode()).isEqualTo(409);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Гонка одинаковых регистраций создаёт ровно одного пользователя и одну корзину")
    void concurrentIdenticalRegistrationsCreateSingleUserAndCart() throws Exception {
        String login = uniqueLogin();
        String email = login + "@example.com";
        int attempts = 5;

        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch ready = new CountDownLatch(attempts);
        CountDownLatch start = new CountDownLatch(1);
        List<HttpResponse<String>> responses = new ArrayList<>(attempts);
        try {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>(attempts);
            for (int i = 0; i < attempts; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return register(login, email);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<HttpResponse<String>> future : futures) {
                responses.add(future.get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        long created = responses.stream().filter(r -> r.statusCode() == 201).count();
        long conflicts = responses.stream().filter(r -> r.statusCode() == 409).count();
        assertThat(created).isEqualTo(1);
        assertThat(conflicts).isEqualTo(attempts - 1);

        Integer usersCount = jdbc.sql("SELECT count(*) FROM users WHERE login = :login")
                .param("login", login)
                .query(Integer.class)
                .single();
        Integer cartsCount = jdbc.sql("""
                        SELECT count(*)
                        FROM carts c
                        JOIN users u ON u.id = c.user_id
                        WHERE u.login = :login
                        """)
                .param("login", login)
                .query(Integer.class)
                .single();
        assertThat(usersCount).isOne();
        assertThat(cartsCount).isOne();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Ошибка создания корзины при регистрации откатывает вставку пользователя в обоих режимах")
    void cartCreationFailureRollsBackUserInsert() throws Exception {
        String login = uniqueLogin();
        doThrow(new DataAccessResourceFailureException("Сбой создания корзины"))
                .when(cartRepository).createEmpty(anyLong(), any(Instant.class));

        HttpResponse<String> response = register(login, login + "@example.com");

        assertThat(response.statusCode()).isEqualTo(500);
        Integer usersCount = jdbc.sql("SELECT count(*) FROM users WHERE login = :login")
                .param("login", login)
                .query(Integer.class)
                .single();
        assertThat(usersCount).isZero();
    }

    private record Account(long id, String login, String token) {
    }

    private Account registerAndLogin() throws Exception {
        String login = uniqueLogin();
        HttpResponse<String> registered = register(login, login + "@example.com");
        assertThat(registered.statusCode()).as("register: %s", registered.body()).isEqualTo(201);
        long id = json(registered).get("id").asLong();

        HttpResponse<String> loggedIn = login(login, PASSWORD);
        assertThat(loggedIn.statusCode()).as("login: %s", loggedIn.body()).isEqualTo(200);
        return new Account(id, login, json(loggedIn).get("accessToken").asString());
    }

    private HttpResponse<String> register(String login, String email) throws Exception {
        return post("/auth/register", Map.of(
                "login", login,
                "password", PASSWORD,
                "name", "Test User",
                "email", email));
    }

    private HttpResponse<String> login(String login, String password) throws Exception {
        HttpRequest request = request("/auth/login")
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", nextLoginIp())
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonMapper.writeValueAsString(Map.of("login", login, "password", password))))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Уникальный доверенный IP на каждый вход: protected Shop ограничивает попытки входа по IP.
     */
    private String nextLoginIp() {
        int index = loginIpCounter.incrementAndGet();
        return "198.19." + (index / 250) + "." + (index % 250 + 1);
    }

    private HttpResponse<String> getProfile(long id, String token) throws Exception {
        HttpRequest request = request("/users/" + id)
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Object body) throws Exception {
        HttpRequest request = request(path)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body)))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + BASE_PATH + path))
                .timeout(Duration.ofSeconds(5))
                .header("X-Request-Id", UUID.randomUUID().toString());
    }

    private JsonNode json(HttpResponse<String> response) {
        return jsonMapper.readTree(response.body());
    }

    private static String uniqueLogin() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
