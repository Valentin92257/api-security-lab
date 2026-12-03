package lab.shop.logging;

import lab.contracts.detector.model.AccessLog;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.json.ContractValidationException;
import lab.contracts.json.ContractValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccessLogFactoryTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final String HASH = "a".repeat(64);
    private static final String SAMPLE_JWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.forged-signature-value";

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private final AccessLogFactory factory = new AccessLogFactory(
            Clock.fixed(T0, ZoneOffset.UTC),
            new ClientIpResolver(new AccessLogProperties(8388608, List.of("127.0.0.1/32"))),
            new ContractValidator()
    );

    @Test
    @DisplayName("Формирует валидный AccessLog по контракту и маскирует секреты в path и User-Agent")
    void buildsValidContractAccessLogAndMasksSecretsInPathAndUserAgent() {
        UUID requestId = UUID.fromString("01234567-89ab-4cde-8fab-0123456789ab");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/orders/123");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("Authorization", "Bearer top-secret-jwt-value");
        request.addHeader("User-Agent", "lab-runner/1.0 Bearer secret-ua-token password=ua-pass");

        String rawPath = "/api/v1/orders/123?password=query-secret&token=" + SAMPLE_JWT;
        AccessLog log = factory.create(
                1,
                requestId,
                request,
                rawPath,
                7L,
                "/api/v1/orders/{orderId}",
                200,
                162L,
                12_500_000L,
                HASH
        );

        assertThat(log.getSequence()).isEqualTo(1);
        assertThat(log.getRequestId()).isEqualTo(requestId);
        assertThat(log.getTime().toInstant()).isEqualTo(T0);
        assertThat(log.getRemoteAddr()).isEqualTo("198.51.100.7");
        assertThat(log.getUser()).isEqualTo(7L);
        assertThat(log.getMethod()).isEqualTo("GET");
        assertThat(log.getPath()).isEqualTo("/api/v1/orders/123?password=***&token=***");
        assertThat(log.getRoute()).isEqualTo("/api/v1/orders/{orderId}");
        assertThat(log.getStatus()).isEqualTo(200);
        assertThat(log.getBytes()).isEqualTo(162L);
        assertThat(log.getRequestTime()).isEqualTo(0.0125);
        assertThat(log.getUserAgent()).doesNotContain("secret-ua-token", "ua-pass").contains("***");
        assertThat(log.getReqHash()).isEqualTo(HASH);

        String serialized = codec.writeAsString(log);
        assertThat(serialized).doesNotContain(
                "query-secret", SAMPLE_JWT, "top-secret-jwt-value", "secret-ua-token", "ua-pass");
    }

    @Test
    @DisplayName("Сохраняет обязательные nullable-поля как null при сериализации")
    void preservesRequiredNullableFieldsAsNull() {
        UUID requestId = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setRemoteAddr("192.0.2.15");

        AccessLog log = factory.create(
                2,
                requestId,
                request,
                "/api/v1/auth/login",
                null,
                null,
                401,
                95L,
                5_000_000L,
                null
        );

        String json = codec.writeAsString(log);
        assertThat(json).contains("\"user\":null", "\"route\":null", "\"user_agent\":null", "\"req_hash\":null");
    }

    @Test
    @DisplayName("Отклоняет нарушение схемы без тихого усечения полей")
    void rejectsContractViolationsWithoutSilentTruncation() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.setRemoteAddr("192.0.2.15");

        String oversizedPath = "/api/v1/products?q=" + "a".repeat(8200);
        assertThatThrownBy(() -> factory.create(
                1, UUID.randomUUID(), request, oversizedPath, null, null, 200, 0L, 1_000_000L, null))
                .isInstanceOf(ContractValidationException.class);

        assertThatThrownBy(() -> factory.create(
                0, UUID.randomUUID(), request, "/api/v1/products", null, null, 200, 0L, 1_000_000L, null))
                .isInstanceOf(ContractValidationException.class);
    }
}
