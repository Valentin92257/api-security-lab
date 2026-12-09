package lab.shop.api;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import lab.contracts.shop.model.*;
import lab.shop.api.security.JwtProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.spec.SecretKeySpec;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ActiveProfiles("protected")
class ProtectedRequestValidationEndpointTest extends AbstractShopEndpointTest {

    private static final long CURRENT_USER_ID = 1L;
    private static final long ORDER_ID = 50L;
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final String POLICY_ID = "shop.request-validation";

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private JsonMapper jsonMapper;

    private final Logger decisionLogger = (Logger) LoggerFactory.getLogger("lab.decision");
    private final List<JsonNode> decisions = new CopyOnWriteArrayList<>();
    private AppenderBase<ILoggingEvent> decisionAppender;

    @BeforeEach
    void attachDecisionAppender() {
        decisions.clear();
        decisionAppender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                decisions.add(jsonMapper.readTree(event.getFormattedMessage()));
            }
        };
        decisionAppender.start();
        decisionLogger.addAppender(decisionAppender);
    }

    @AfterEach
    void detachDecisionAppender() {
        decisionLogger.detachAppender(decisionAppender);
        decisionAppender.stop();
        decisions.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/products?limit=10",
            "/products?offset=0",
            "/products?sort=id",
            "/products?q=lamp&limit=10",
            "/products?=1",
            "/products?&q=lamp",
            "/products?q=lamp&"
    })
    @DisplayName("GET /products отклоняет неизвестные query-параметры с 400 до вызова сервиса и пишет DecisionLog")
    void productsRejectsUnknownQueryParameters(String path) throws Exception {
        HttpResponse<String> response = get(path, tokenFor(CURRENT_USER_ID));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(productService);
        assertBlockedDecision(response, "UNKNOWN_QUERY_PARAM");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/products?q=a&q=b",
            "/products?q=&q="
    })
    @DisplayName("GET /products отклоняет дублирующийся параметр q с 400 до вызова сервиса и пишет DecisionLog")
    void productsRejectsDuplicateQueryParameter(String path) throws Exception {
        HttpResponse<String> response = get(path, tokenFor(CURRENT_USER_ID));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(productService);
        assertBlockedDecision(response, "DUPLICATE_QUERY_PARAM");
    }

    @Test
    @DisplayName("GET /products с одиночным пустым ?q= проходит валидацию без блокировок в DecisionLog")
    void productsAllowsSingleEmptyQueryParameter() throws Exception {
        when(productService.searchProducts("")).thenReturn(List.of());

        HttpResponse<String> response = get("/products?q=", tokenFor(CURRENT_USER_ID));

        assertJsonResponse(response, 200, "Products");
        verify(productService).searchProducts("");
        String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
        assertThat(decisions.stream()
                .filter(node -> requestId.equals(node.path("requestId").asString())
                        && POLICY_ID.equals(node.path("policyId").asString())))
                .isEmpty();
    }

    static Stream<Arguments> nonSearchOperationsWithQuery() {
        return Stream.of(
                Arguments.of("POST", "/auth/register?extra=1", null, "{\"login\":\"alice\",\"password\":\"password123\",\"name\":\"Alice\",\"email\":\"alice@example.com\"}"),
                Arguments.of("POST", "/auth/login?extra=1", null, "{\"login\":\"alice\",\"password\":\"password123\"}"),
                Arguments.of("GET", "/users/1?extra=1", "token", null),
                Arguments.of("GET", "/cart?userId=2", "token", null),
                Arguments.of("PUT", "/cart/items/1?extra=1", "token", "{\"quantity\":1}"),
                Arguments.of("PUT", "/cart/coupon?extra=1", "token", "{\"code\":\"SAVE10\"}"),
                Arguments.of("POST", "/orders?extra=1", "token", "{\"cartRevision\":1,\"quotedTotal\":1500}"),
                Arguments.of("GET", "/orders/1?extra=1", "token", null)
        );
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("nonSearchOperationsWithQuery")
    @DisplayName("Все маршруты кроме GET /products отклоняют любые query-параметры с 400 до сервиса")
    void nonSearchRoutesRejectAnyQueryParameters(String method, String path, String authMarker, String body) throws Exception {
        String token = authMarker == null ? null : tokenFor(CURRENT_USER_ID);
        HttpRequest.Builder builder = request(path, token);
        if (path.startsWith("/orders?")) {
            builder.header("Idempotency-Key", "idem-key-1234567890");
        }
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }

        HttpResponse<String> response = send(builder);

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(authService, userService, productService, cartService, orderService);
        assertBlockedDecision(response, "UNKNOWN_QUERY_PARAM");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/products",
            "/cart",
            "/users/1",
            "/orders/50"
    })
    @DisplayName("GET с непустым телом в protected отклоняется с 400 до сервиса и пишет DecisionLog")
    void getWithBodyIsRejected(String path) throws Exception {
        HttpResponse<String> response = send(request(path, tokenFor(CURRENT_USER_ID))
                .header("Content-Type", "application/json")
                .method("GET", HttpRequest.BodyPublishers.ofString("{\"unexpected\":true}")));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(authService, userService, productService, cartService, orderService);
        assertBlockedDecision(response, "UNEXPECTED_REQUEST_BODY");
    }

    @Test
    @DisplayName("JWT с чужой подписью, iss, aud, alg=none, будущим nbf или битым sub на GET /products дают 401")
    void invalidJwtVariantsReturnUnauthorizedOnHttp() throws Exception {
        String otherSecret = "another-secret-at-least-32-bytes-long-9876543210";
        Instant now = Instant.now();
        List<String> invalidTokens = List.of(
                signToken(otherSecret, jwtProperties.issuer(), jwtProperties.audience(), "1", now, now.plusSeconds(300)),
                signToken(jwtProperties.secret(), "urn:lab:shop:vulnerable", jwtProperties.audience(), "1", now, now.plusSeconds(300)),
                signToken(jwtProperties.secret(), jwtProperties.issuer(), "shop-vulnerable", "1", now, now.plusSeconds(300)),
                unsignedToken(),
                signToken(jwtProperties.secret(), jwtProperties.issuer(), jwtProperties.audience(), "1", now.plusSeconds(60), now.plusSeconds(300)),
                signToken(jwtProperties.secret(), jwtProperties.issuer(), jwtProperties.audience(), "0", now, now.plusSeconds(300)),
                signToken(jwtProperties.secret(), jwtProperties.issuer(), jwtProperties.audience(), "abc", now, now.plusSeconds(300)),
                signToken(jwtProperties.secret(), jwtProperties.issuer(), jwtProperties.audience(), null, now, now.plusSeconds(300))
        );

        for (String token : invalidTokens) {
            HttpResponse<String> response = get("/products", token);
            assertProblem(response, 401, "UNAUTHORIZED");
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        }
        verifyNoInteractions(productService);
    }

    @Test
    @DisplayName("Один валидный access JWT многократно принимается на разных защищённых маршрутах")
    void validAccessTokenIsReusableAcrossRequests() throws Exception {
        String token = tokenFor(CURRENT_USER_ID);
        when(userService.getUser(CURRENT_USER_ID))
                .thenReturn(new User(CURRENT_USER_ID, "alice", "Alice", "alice@example.com"));
        when(productService.searchProducts("")).thenReturn(List.of(
                new Product(1L, "Лампа", "Описание", 1500, Product.CurrencyEnum.RUB)));
        when(cartService.getCart()).thenReturn(new Cart(10L, CURRENT_USER_ID, 0L, List.of(), null,
                0L, 0L, 0L, Cart.CurrencyEnum.RUB, T0.atOffset(ZoneOffset.UTC)));
        when(orderService.getOrder(ORDER_ID)).thenReturn(new Order(ORDER_ID, CURRENT_USER_ID, 10L, 1L,
                List.of(new LineItem(1L, "Лампа", 1, 1500, 1500L)), null,
                1500L, 0L, 1500L, Order.CurrencyEnum.RUB, T0.atOffset(ZoneOffset.UTC)));

        assertJsonResponse(get("/users/" + CURRENT_USER_ID, token), 200, "User");
        assertJsonResponse(get("/products", token), 200, "Products");
        assertJsonResponse(get("/cart", token), 200, "Cart");
        assertJsonResponse(get("/orders/" + ORDER_ID, token), 200, "Order5");
    }

    @Test
    @DisplayName("Поддельные заголовки X-User-Id, X-Owner-Id, X-Role, X-Shop-Mode не дают доступа и не отключают защиту")
    void forgedAuthorityAndModeHeadersAreIgnored() throws Exception {
        HttpResponse<String> unauthenticated = send(request("/cart", null)
                .header("X-User-Id", "1")
                .header("X-Owner-Id", "1")
                .header("X-Role", "ADMIN")
                .header("X-Shop-Mode", "VULNERABLE")
                .GET());
        assertProblem(unauthenticated, 401, "UNAUTHORIZED");

        HttpResponse<String> forgedModeWithUnknownQuery = send(request("/products?limit=5", tokenFor(CURRENT_USER_ID))
                .header("X-User-Id", "2")
                .header("X-Owner-Id", "2")
                .header("X-Role", "ADMIN")
                .header("X-Shop-Mode", "VULNERABLE")
                .GET());
        assertProblem(forgedModeWithUnknownQuery, 400, "INVALID_REQUEST");

        verifyNoInteractions(cartService, productService);
    }

    private void assertBlockedDecision(HttpResponse<String> response, String expectedReason) {
        String requestId = response.headers().firstValue("X-Request-Id").orElseThrow();
        List<JsonNode> matched = decisions.stream()
                .filter(node -> requestId.equals(node.path("requestId").asString())
                        && POLICY_ID.equals(node.path("policyId").asString()))
                .toList();
        assertThat(matched).hasSize(1);
        JsonNode entry = matched.getFirst();
        assertThat(entry.get("kind").asString()).isEqualTo("SECURITY");
        assertThat(entry.get("decision").asString()).isEqualTo("BLOCK");
        assertThat(entry.get("reason").asString()).isEqualTo(expectedReason);
    }

    private static String signToken(String secret, String issuer, String audience, String subject,
                                    Instant notBefore, Instant expiresAt) {
        SecretKeySpec key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        JwtEncoder encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .issuedAt(notBefore)
                .notBefore(notBefore)
                .expiresAt(expiresAt);
        if (subject != null) {
            claims.subject(subject);
        }
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build()))
                .getTokenValue();
    }

    private static String unsignedToken() {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = encoder.encodeToString(
                "{\"sub\":\"1\",\"exp\":9999999999}".getBytes(StandardCharsets.UTF_8));
        return header + "." + payload + ".";
    }
}
