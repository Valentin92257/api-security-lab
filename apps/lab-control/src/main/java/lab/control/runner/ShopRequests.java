package lab.control.runner;

import lab.contracts.json.ContractJsonCodec;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Типовые запросы сценариев к Shop: регистрация, вход, вызовы с JWT и разбор результата.
 */
@Component
class ShopRequests {
    private static final String REGISTER_ROUTE = "/api/v1/auth/register";
    private static final String LOGIN_ROUTE = "/api/v1/auth/login";
    private static final String USERS_ROUTE = "/api/v1/users/";
    private static final String PRODUCTS_ROUTE = "/api/v1/products";
    private static final String CART_ROUTE = "/api/v1/cart";
    private static final String CART_ITEM_ROUTE = "/api/v1/cart/items/";
    private static final String CART_COUPON_ROUTE = "/api/v1/cart/coupon";
    private static final String ORDERS_ROUTE = "/api/v1/orders";

    private final ShopContractValidator validator;
    private final JsonMapper json;

    ShopRequests(ShopContractValidator validator, ContractJsonCodec codec) {
        this.validator = validator;
        this.json = codec.jsonMapper();
    }

    StepRequest register(GatewayTarget target, String clientIp, String login, String password,
                         String name, String email) {
        Objects.requireNonNull(login);
        Objects.requireNonNull(password);
        Objects.requireNonNull(name);
        Objects.requireNonNull(email);
        requireClientIp(clientIp);
        var body = json.createObjectNode()
                .put("login", login)
                .put("password", password)
                .put("name", name)
                .put("email", email);
        String payload = json.writeValueAsString(body);
        validator.validateRegisterRequest(payload);
        return new StepRequest(target, "POST", REGISTER_ROUTE,
                Map.of("Content-Type", "application/json", "X-Forwarded-For", clientIp), payload);
    }

    StepRequest login(GatewayTarget target, String clientIp, String login, String password) {
        Objects.requireNonNull(login);
        Objects.requireNonNull(password);
        requireClientIp(clientIp);
        var body = json.createObjectNode().put("login", login).put("password", password);
        String payload = json.writeValueAsString(body);
        validator.validateLoginRequest(payload);
        return new StepRequest(target, "POST", LOGIN_ROUTE,
                Map.of("Content-Type", "application/json", "X-Forwarded-For", clientIp), payload);
    }

    StepRequest getProfile(GatewayTarget target, String clientIp, String token, long userId) {
        return authorized(target, clientIp, token, "GET", USERS_ROUTE + userId, null);
    }

    StepRequest browseCatalog(GatewayTarget target, String clientIp, String token, String query) {
        return authorized(target, clientIp, token, "GET", catalogRoute(query), null);
    }

    StepRequest getCart(GatewayTarget target, String clientIp, String token) {
        return authorized(target, clientIp, token, "GET", CART_ROUTE, null);
    }

    StepRequest setCartItem(GatewayTarget target, String clientIp, String token, long productId, int quantity) {
        String payload = json.writeValueAsString(json.createObjectNode().put("quantity", quantity));
        validator.validateSetQuantityRequest(payload);
        return authorized(target, clientIp, token, "PUT", CART_ITEM_ROUTE + productId, payload);
    }

    StepRequest selectCoupon(GatewayTarget target, String clientIp, String token, String code) {
        Objects.requireNonNull(code);
        String payload = json.writeValueAsString(json.createObjectNode().put("code", code));
        validator.validateSelectCouponRequest(payload);
        return authorized(target, clientIp, token, "PUT", CART_COUPON_ROUTE, payload);
    }

    StepRequest checkout(GatewayTarget target, String clientIp, String token,
                         String idempotencyKey, long cartRevision, long quotedTotal) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key must not be blank");
        }
        String payload = json.writeValueAsString(json.createObjectNode()
                .put("cartRevision", cartRevision)
                .put("quotedTotal", quotedTotal));
        validator.validateCheckoutRequest(payload);
        return authorized(target, clientIp, token, "POST", ORDERS_ROUTE, payload,
                Map.of("Idempotency-Key", idempotencyKey));
    }

    StepRequest getOrder(GatewayTarget target, String clientIp, String token, long orderId) {
        return authorized(target, clientIp, token, "GET", ORDERS_ROUTE + "/" + orderId, null);
    }

    static StepRequest authorized(GatewayTarget target, String clientIp, String token,
                                  String method, String route, String jsonBody) {
        return authorized(target, clientIp, token, method, route, jsonBody, Map.of());
    }

    static StepRequest authorized(GatewayTarget target, String clientIp, String token,
                                  String method, String route, String jsonBody,
                                  Map<String, String> extraHeaders) {
        requireClientIp(clientIp);
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Access token must not be blank");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token);
        if (jsonBody != null) {
            headers.put("Content-Type", "application/json");
        }
        headers.put("X-Forwarded-For", clientIp);
        if (extraHeaders != null && !extraHeaders.isEmpty()) {
            headers.putAll(extraHeaders);
        }
        return new StepRequest(target, method, route, Map.copyOf(headers), jsonBody);
    }

    static boolean succeeded(StepResponse response, int status) {
        return response.result().outcome() == StepOutcome.RESPONSE
                && Integer.valueOf(status).equals(response.result().status());
    }

    static boolean matchesStatus(StepResponse response, Set<Integer> expectedStatuses) {
        return response.result().outcome() == StepOutcome.RESPONSE
                && response.result().status() != null
                && expectedStatuses.contains(response.result().status());
    }

    static String accessToken(StepResponse login) {
        if (!succeeded(login, 200) || login.body() == null) {
            return null;
        }
        JsonNode token = login.body().get("accessToken");
        return token != null && token.isString() ? token.asString() : null;
    }

    static Long longField(StepResponse response, String field) {
        if (response.body() == null) {
            return null;
        }
        JsonNode value = response.body().get(field);
        return value != null && value.isIntegralNumber() ? value.asLong() : null;
    }

    private static String catalogRoute(String query) {
        if (query == null || query.isEmpty()) {
            return PRODUCTS_ROUTE;
        }
        return UriComponentsBuilder.fromPath(PRODUCTS_ROUTE)
                .queryParam("q", "{q}")
                .encode()
                .buildAndExpand(query)
                .toUriString();
    }

    private static void requireClientIp(String clientIp) {
        if (clientIp == null || clientIp.isBlank() || clientIp.length() < 2 || clientIp.length() > 45) {
            throw new IllegalArgumentException("Client IP must be 2..45 non-blank characters");
        }
    }
}
