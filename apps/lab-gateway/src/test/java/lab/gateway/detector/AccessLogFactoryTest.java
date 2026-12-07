package lab.gateway.detector;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import lab.contracts.json.ContractValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class AccessLogFactoryTest {
    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
    private final AccessLogFactory factory = new AccessLogFactory(properties(List.of("10.0.0.0/8", "::1/128")),
            new ContractValidator(), Clock.fixed(NOW, ZoneOffset.UTC));

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            10.1.2.3  | 198.51.100.7             | 198.51.100.7
            ::1       | 2001:db8::7              | 2001:db8::7
            127.0.0.1 | 198.51.100.7             | 127.0.0.1
            10.1.2.3  | 198.51.100.7, 10.9.9.9   | 10.1.2.3
            10.1.2.3  | not-an-ip                | 10.1.2.3
            10.1.2.3  |                          | 10.1.2.3
            """)
    void trustsForwardedForOnlyFromConfiguredProxies(String peer, String forwarded, String expected) {
        var request = request("GET", "/api/v1/products");
        request.setRemoteAddr(peer);
        if (forwarded != null) {
            request.addHeader("X-Forwarded-For", forwarded);
        }
        assertThat(factory.clientAddress(request)).isEqualTo(expected);
    }

    @Test
    void ignoresRepeatedForwardedForHeaders() {
        var request = request("GET", "/api/v1/products");
        request.setRemoteAddr("10.1.2.3");
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("X-Forwarded-For", "198.51.100.8");
        assertThat(factory.clientAddress(request)).isEqualTo("10.1.2.3");
    }

    @Test
    void buildsAContractRecordWithoutSecrets() {
        UUID id = UUID.randomUUID();
        var request = request("post", "/api/v1/auth/login");
        request.setQueryString("token=query-secret&q=lamp");
        request.setRemoteAddr("10.1.2.3");
        request.addHeader("X-Forwarded-For", "198.51.100.7");
        request.addHeader("User-Agent", "lab-runner/1.0");
        var entry = factory.create(3, id, request, 401, 120, Duration.ofMillis(250).toNanos(), null);

        assertThat(entry.getSequence()).isEqualTo(3);
        assertThat(entry.getRequestId()).isEqualTo(id);
        assertThat(entry.getTime().toInstant()).isEqualTo(NOW);
        assertThat(entry.getRemoteAddr()).isEqualTo("198.51.100.7");
        assertThat(entry.getUser()).isNull();
        assertThat(entry.getMethod()).isEqualTo("POST");
        assertThat(entry.getPath()).isEqualTo("/api/v1/auth/login?token=***&q=lamp");
        assertThat(entry.getRoute()).isNull();
        assertThat(entry.getStatus()).isEqualTo(401);
        assertThat(entry.getBytes()).isEqualTo(120);
        assertThat(entry.getRequestTime()).isEqualTo(0.25);
        assertThat(entry.getUserAgent()).isEqualTo("lab-runner/1.0");
        assertThat(entry.getReqHash()).isNull();
    }

    private static MockHttpServletRequest request(String method, String uri) {
        var request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        return request;
    }

    private static GatewayDetectorProperties properties(List<String> trusted) {
        return new GatewayDetectorProperties(URI.create("http://lab-detector:8080"), "token", Duration.ofSeconds(1),
                Duration.ofSeconds(1), 100, 10, 1, Duration.ofMillis(10), Duration.ofMillis(20), trusted);
    }
}
