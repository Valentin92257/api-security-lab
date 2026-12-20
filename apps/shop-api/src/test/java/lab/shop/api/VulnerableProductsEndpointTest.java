package lab.shop.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;

import java.net.http.HttpResponse;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ActiveProfiles(value = "vulnerable", inheritProfiles = false)
class VulnerableProductsEndpointTest extends ProductsEndpointTest {

    @Test
    @DisplayName("Vulnerable Shop не отклоняет неизвестные query-параметры до сервиса")
    void unknownQueryParametersAreNotRejectedInVulnerable() throws Exception {
        when(productService.searchProducts("lamp")).thenReturn(List.of());

        HttpResponse<String> response = get("/products?q=lamp&limit=10", tokenFor(1L));

        assertJsonResponse(response, 200, "Products");
        verify(productService).searchProducts("lamp");
    }
}
