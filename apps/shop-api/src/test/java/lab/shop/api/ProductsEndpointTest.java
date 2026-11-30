package lab.shop.api;

import lab.contracts.shop.model.Product;
import lab.shop.api.exception.BadRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpResponse;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ActiveProfiles("protected")
class ProductsEndpointTest extends AbstractShopEndpointTest {

    private static final long CURRENT_USER_ID = 1L;

    @Test
    @DisplayName("GET /products без параметра q передаёт пустую строку и сериализует поля Product")
    void searchWithoutQueryUsesEmptyString() throws Exception {
        when(productService.searchProducts("")).thenReturn(List.of(
                new Product(1L, "Amber Lamp", "Desk lighting", 1500, Product.CurrencyEnum.RUB)));

        HttpResponse<String> response = get("/products", tokenFor(CURRENT_USER_ID));

        JsonNode body = assertJsonResponse(response, 200, "Products");
        assertThat(body.isArray()).isTrue();
        assertThat(body.size()).isOne();
        JsonNode item = body.get(0);
        assertThat(item.get("id").asLong()).isEqualTo(1L);
        assertThat(item.get("name").asString()).isEqualTo("Amber Lamp");
        assertThat(item.get("description").asString()).isEqualTo("Desk lighting");
        assertThat(item.get("price").asInt()).isEqualTo(1500);
        assertThat(item.get("currency").asString()).isEqualTo("RUB");
        assertThat(item.has("published")).isFalse();
        verify(productService).searchProducts("");
    }

    @Test
    @DisplayName("GET /products?q=... передаёт параметр в сервис и возвращает совпадения")
    void searchWithQueryPassesValueToService() throws Exception {
        when(productService.searchProducts("lamp")).thenReturn(List.of(
                new Product(2L, "Lamp", "Light", 500, Product.CurrencyEnum.RUB)));

        HttpResponse<String> response = get("/products?q=" + encode("lamp"), tokenFor(CURRENT_USER_ID));

        JsonNode body = assertJsonResponse(response, 200, "Products");
        assertThat(body.size()).isOne();
        assertThat(body.get(0).get("id").asLong()).isEqualTo(2L);
        verify(productService).searchProducts("lamp");
    }

    @Test
    @DisplayName("GET /products без совпадений возвращает пустой JSON-массив")
    void searchWithNoMatchesReturnsEmptyArray() throws Exception {
        when(productService.searchProducts("absent")).thenReturn(List.of());

        HttpResponse<String> response = get("/products?q=absent", tokenFor(CURRENT_USER_ID));

        JsonNode body = assertJsonResponse(response, 200, "Products");
        assertThat(body.isArray()).isTrue();
        assertThat(body.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("BadRequestException из сервиса возвращается как 400 INVALID_REQUEST")
    void invalidQueryReturnsBadRequest() throws Exception {
        String longQuery = "a".repeat(121);
        when(productService.searchProducts(longQuery)).thenThrow(new BadRequestException("слишком длинный q"));

        HttpResponse<String> response = get("/products?q=" + longQuery, tokenFor(CURRENT_USER_ID));

        assertProblem(response, 400, "INVALID_REQUEST");
    }

    @Test
    @DisplayName("GET /products без токена возвращает 401 и не обращается к сервису")
    void withoutTokenIsUnauthorized() throws Exception {
        HttpResponse<String> response = get("/products", null);

        assertProblem(response, 401, "UNAUTHORIZED");
        verifyNoInteractions(productService);
    }
}
