package lab.shop.api;

import lab.contracts.shop.model.*;
import lab.shop.api.exception.BadRequestException;
import lab.shop.api.exception.NotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ActiveProfiles("protected")
class CartEndpointTest extends AbstractShopEndpointTest {

    private static final long CURRENT_USER_ID = 1L;
    private static final long CART_ID = 10L;
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    @DisplayName("GET /cart возвращает 200 и сериализованную корзину")
    void getCartReturnsCart() throws Exception {
        Cart empty = new Cart(CART_ID, CURRENT_USER_ID, 0L, List.of(), null,
                0L, 0L, 0L, Cart.CurrencyEnum.RUB, T0.atOffset(ZoneOffset.UTC));
        when(cartService.getCart()).thenReturn(empty);

        HttpResponse<String> response = get("/cart", tokenFor(CURRENT_USER_ID));

        JsonNode body = assertJsonResponse(response, 200, "Cart");
        assertThat(body.get("id").asLong()).isEqualTo(CART_ID);
        assertThat(body.get("userId").asLong()).isEqualTo(CURRENT_USER_ID);
        assertThat(body.get("revision").asLong()).isZero();
        assertThat(body.get("items").isArray()).isTrue();
        assertThat(body.get("coupon").isNull()).isTrue();
        assertThat(body.get("currency").asString()).isEqualTo("RUB");
    }

    @Test
    @DisplayName("GET /cart без токена возвращает 401")
    void getCartWithoutTokenIsUnauthorized() throws Exception {
        HttpResponse<String> response = get("/cart", null);

        assertProblem(response, 401, "UNAUTHORIZED");
        verifyNoInteractions(cartService);
    }

    @Test
    @DisplayName("GET /cart при NotFoundException возвращает 404 NOT_FOUND")
    void getCartWhenMissingReturns404() throws Exception {
        when(cartService.getCart()).thenThrow(new NotFoundException("Корзина не найдена"));

        HttpResponse<String> response = get("/cart", tokenFor(CURRENT_USER_ID));

        assertProblem(response, 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("PUT /cart/items/{productId} передаёт productId и quantity, возвращает обновлённую корзину")
    void setCartQuantityUpdatesCart() throws Exception {
        Cart updated = new Cart(CART_ID, CURRENT_USER_ID, 1L,
                List.of(new LineItem(5L, "Лампа", 2, 1500, 3000L)),
                null, 3000L, 0L, 3000L, Cart.CurrencyEnum.RUB, T0.atOffset(ZoneOffset.UTC));
        when(cartService.setCartQuantity(eq(5L), eq(new SetQuantityRequest(2)))).thenReturn(updated);

        HttpResponse<String> response = put("/cart/items/5", Map.of("quantity", 2), tokenFor(CURRENT_USER_ID));

        JsonNode body = assertJsonResponse(response, 200, "Cart");
        assertThat(body.get("revision").asLong()).isEqualTo(1L);
        assertThat(body.get("subtotal").asLong()).isEqualTo(3000L);
        assertThat(body.get("items").get(0).get("quantity").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("PUT /cart/items/{productId} с BadRequestException возвращает 400 INVALID_REQUEST")
    void setCartQuantityBadRequestReturns400() throws Exception {
        when(cartService.setCartQuantity(eq(5L), any())).thenThrow(new BadRequestException("неверный quantity"));

        HttpResponse<String> response = put("/cart/items/5", Map.of(), tokenFor(CURRENT_USER_ID));

        assertProblem(response, 400, "INVALID_REQUEST");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"quantity\":\"2\"}",
            "{\"quantity\":2.0}",
            "{\"quantity\":1,\"quantity\":2}",
            "{\"quantity\":1,\"userId\":99}"
    })
    @EmptySource
    @DisplayName("Ошибки типов, пустое тело, повторные и неизвестные поля quantity отклоняются до вызова сервиса")
    void invalidQuantityJsonDoesNotReachService(String body) throws Exception {
        HttpResponse<String> response = send(request("/cart/items/5", tokenFor(CURRENT_USER_ID))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body)));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(cartService);
    }

    @Test
    @DisplayName("PUT /cart/items/{productId} с нечисловым id возвращает 400 до вызова сервиса")
    void setCartQuantityMalformedIdReturns400() throws Exception {
        HttpResponse<String> response = put("/cart/items/abc", Map.of("quantity", 1), tokenFor(CURRENT_USER_ID));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(cartService);
    }

    @Test
    @DisplayName("PUT /cart/items/{productId} при NotFoundException возвращает 404")
    void setCartQuantityMissingProductReturns404() throws Exception {
        when(cartService.setCartQuantity(eq(99L), any())).thenThrow(new NotFoundException("Товар не найден"));

        HttpResponse<String> response = put("/cart/items/99", Map.of("quantity", 1), tokenFor(CURRENT_USER_ID));

        assertProblem(response, 404, "NOT_FOUND");
    }

    @Test
    @DisplayName("PUT /cart/items/{productId} без токена возвращает 401")
    void setCartQuantityWithoutTokenIsUnauthorized() throws Exception {
        HttpResponse<String> response = put("/cart/items/5", Map.of("quantity", 1), null);

        assertProblem(response, 401, "UNAUTHORIZED");
        verifyNoInteractions(cartService);
    }

    @Test
    @DisplayName("PUT /cart/coupon возвращает 200 и корзину с купоном")
    void selectCartCouponUpdatesCart() throws Exception {
        Cart updated = new Cart(CART_ID, CURRENT_USER_ID, 2L,
                List.of(new LineItem(5L, "Лампа", 1, 1000, 1000L)),
                new CartCoupon("SAVE10", 10, CartCoupon.EligibilityEnum.VALID),
                1000L, 100L, 900L, Cart.CurrencyEnum.RUB, T0.atOffset(ZoneOffset.UTC));
        when(cartService.selectCoupon(eq(new SelectCouponRequest(" save10 ")))).thenReturn(updated);

        HttpResponse<String> response = put("/cart/coupon", Map.of("code", " save10 "), tokenFor(CURRENT_USER_ID));

        JsonNode body = assertJsonResponse(response, 200, "Cart");
        assertThat(body.get("revision").asLong()).isEqualTo(2L);
        assertThat(body.get("coupon").get("code").asString()).isEqualTo("SAVE10");
        assertThat(body.get("coupon").get("eligibility").asString()).isEqualTo("VALID");
        assertThat(body.get("discount").asLong()).isEqualTo(100L);
        assertThat(body.get("total").asLong()).isEqualTo(900L);
    }

    @Test
    @DisplayName("PUT /cart/coupon без токена возвращает 401")
    void selectCartCouponWithoutTokenIsUnauthorized() throws Exception {
        HttpResponse<String> response = put("/cart/coupon", Map.of("code", "SAVE10"), null);

        assertProblem(response, 401, "UNAUTHORIZED");
        verifyNoInteractions(cartService);
    }

    @Test
    @DisplayName("PUT /cart/coupon при NotFoundException возвращает 404")
    void selectUnknownCouponReturns404() throws Exception {
        when(cartService.selectCoupon(any())).thenThrow(new NotFoundException("Купон не найден"));

        HttpResponse<String> response = put("/cart/coupon", Map.of("code", "NOPE"), tokenFor(CURRENT_USER_ID));

        assertProblem(response, 404, "NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{",
            "{\"code\":123}",
            "{\"code\":\"SAVE10\",\"extra\":true}",
            "{\"code\":\"SAVE10\",\"code\":\"SAVE20\"}",
            "{\"code\":\"SAVE10\"} {}"
    })
    @EmptySource
    @DisplayName("Некорректный JSON купона отклоняется до вызова сервиса в обоих режимах")
    void invalidCouponJsonDoesNotReachService(String body) throws Exception {
        HttpResponse<String> response = send(request("/cart/coupon", tokenFor(CURRENT_USER_ID))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body)));

        assertProblem(response, 400, "INVALID_REQUEST");
        verifyNoInteractions(cartService);
    }
}
