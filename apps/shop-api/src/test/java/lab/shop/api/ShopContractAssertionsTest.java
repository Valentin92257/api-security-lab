package lab.shop.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShopContractAssertionsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"id\":1,\"login\":\"alice\",\"name\":\"Alice\"}",
            "{\"id\":1,\"login\":\"alice\",\"name\":\"Alice\",\"email\":null}",
            "{\"id\":1,\"login\":\"alice\",\"name\":\"Alice\",\"email\":\"invalid\"}",
            "{\"id\":0,\"login\":\"alice\",\"name\":\"Alice\",\"email\":\"alice@example.com\"}",
            "{\"id\":1,\"login\":\"alice\",\"name\":\"Alice\",\"email\":\"alice@example.com\",\"password\":\"secret\"}"
    })
    @DisplayName("Проверка ответа выявляет пропущенные, null, лишние поля, неверный format и внешний $ref")
    void rejectsInvalidUserResponses(String body) {
        assertThatThrownBy(() -> ShopContractAssertions.assertBodyMatchesResponse(body, "User"))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    @DisplayName("Проверяется схема массива Products из OpenAPI, включая ограничение в 100 товаров")
    void rejectsProductArrayOverContractLimit() {
        String product = "{\"id\":1,\"name\":\"Lamp\",\"description\":\"\",\"price\":100,\"currency\":\"RUB\"}";
        String body = "[" + (product + ",").repeat(100) + product + "]";

        assertThatThrownBy(() -> ShopContractAssertions.assertBodyMatchesResponse(body, "Products"))
                .isInstanceOf(AssertionError.class);
    }
}
