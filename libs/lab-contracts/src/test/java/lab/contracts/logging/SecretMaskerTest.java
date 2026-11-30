package lab.contracts.logging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class SecretMaskerTest {
    private static final String JWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiIsImlzcyI6InVybiJ9."
            + "Qm9ndXNTaWduYXR1cmVWYWx1ZTEyMzQ1Njc4OTA";

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            Authorization: Bearer opaque-token-value-123     | opaque-token-value-123
            header Basic dXNlcjpzZWNyZXQtcGFzc3dvcmQ=         | dXNlcjpzZWNyZXQtcGFzc3dvcmQ
            {"login":"buyer","password":"hunter2-secret"}    | hunter2-secret
            {"password" : "with \\"quotes\\" inside"}        | quotes
            /api/v1/cart?password=query-secret&q=x           | query-secret
            {"accessToken":"opaque-access","tokenType":"Bearer"} | opaque-access
            LAB_DETECTOR_SHOP_TOKEN=env-token-value          | env-token-value
            JWT_SECRET_PROTECTED: env-secret-value           | env-secret-value
            api_key=key-value-123; cookie=session-value      | key-value-123
            set-cookie: SESSION=cookie-value                 | cookie-value
            JSON parse error: Unrecognized token 'Unquoted-Pass9': was expecting | Unquoted-Pass9
            """)
    void masksCredentialShapedFragments(String input, String secret) {
        assertThat(SecretMasker.mask(input)).doesNotContain(secret).contains(SecretMasker.MASK);
    }

    @Test
    void masksJwtAnywhereInText() {
        String masked = SecretMasker.mask("token=" + JWT + " and raw " + JWT + ".");
        assertThat(masked).doesNotContain("eyJ").doesNotContain("Qm9ndXNTaWduYXR1cmVWYWx1ZTEyMzQ1Njc4OTA");
    }

    @Test
    void keepsQuotesSoMaskedJsonStaysReadable() {
        assertThat(SecretMasker.mask("{\"login\":\"buyer\",\"password\":\"hunter2\"}"))
                .isEqualTo("{\"login\":\"buyer\",\"password\":\"***\"}");
        assertThat(SecretMasker.mask("password=hunter2&q=lamp")).isEqualTo("password=***&q=lamp");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http_request",
            "Bearer token is missing or invalid",
            "password должен занимать 8-72 байта UTF-8",
            "{\"tokenType\":\"Bearer\",\"expiresIn\":900}",
            "400 requestId=3caa934e-0b8d-4f78-aebf-3c0bc8576a83: HttpMessageNotReadableException",
            "/api/v1/users/42",
            ""})
    void leavesOrdinaryTextUntouched(String text) {
        assertThat(SecretMasker.mask(text)).isEqualTo(text);
    }

    @Test
    void acceptsNull() {
        assertThat(SecretMasker.mask(null)).isNull();
    }
}
