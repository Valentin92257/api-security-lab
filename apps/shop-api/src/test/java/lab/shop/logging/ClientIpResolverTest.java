package lab.shop.logging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private final ClientIpResolver resolver = new ClientIpResolver(new AccessLogProperties(
            8388608,
            List.of("127.0.0.1/32", "::1/128", "172.16.0.0/12")
    ));

    @Test
    @DisplayName("Принимает одиночный IPv4 из X-Forwarded-For от доверенного прокси")
    void usesSingleValidForwardedIpv4FromTrustedProxy() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.setRemoteAddr("172.18.0.5");
        request.addHeader("X-Forwarded-For", "198.51.100.7");

        assertThat(resolver.resolve(request)).isEqualTo("198.51.100.7");
    }

    @Test
    @DisplayName("Принимает одиночный IPv6 из X-Forwarded-For от доверенного IPv6-прокси")
    void usesSingleValidForwardedIpv6FromTrustedIpv6Proxy() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.setRemoteAddr("::1");
        request.addHeader("X-Forwarded-For", "2001:db8::42");

        assertThat(resolver.resolve(request)).isEqualTo("2001:db8::42");
    }

    @Test
    @DisplayName("Игнорирует X-Forwarded-For от недоверенного отправителя")
    void ignoresForwardedHeaderFromUntrustedSource() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.setRemoteAddr("203.0.113.10");
        request.addHeader("X-Forwarded-For", "198.51.100.7");

        assertThat(resolver.resolve(request)).isEqualTo("203.0.113.10");
    }

    @Test
    @DisplayName("Игнорирует множественные и некорректные значения X-Forwarded-For")
    void ignoresMultipleOrMalformedForwardedValues() {
        MockHttpServletRequest commaList = new MockHttpServletRequest("GET", "/api/v1/products");
        commaList.setRemoteAddr("127.0.0.1");
        commaList.addHeader("X-Forwarded-For", "198.51.100.7, 198.51.100.8");
        assertThat(resolver.resolve(commaList)).isEqualTo("127.0.0.1");

        MockHttpServletRequest duplicateHeaders = new MockHttpServletRequest("GET", "/api/v1/products");
        duplicateHeaders.setRemoteAddr("127.0.0.1");
        duplicateHeaders.addHeader("X-Forwarded-For", "198.51.100.7");
        duplicateHeaders.addHeader("X-Forwarded-For", "198.51.100.8");
        assertThat(resolver.resolve(duplicateHeaders)).isEqualTo("127.0.0.1");

        MockHttpServletRequest hostname = new MockHttpServletRequest("GET", "/api/v1/products");
        hostname.setRemoteAddr("127.0.0.1");
        hostname.addHeader("X-Forwarded-For", "attacker.example.com");
        assertThat(resolver.resolve(hostname)).isEqualTo("127.0.0.1");

        MockHttpServletRequest withPort = new MockHttpServletRequest("GET", "/api/v1/products");
        withPort.setRemoteAddr("127.0.0.1");
        withPort.addHeader("X-Forwarded-For", "198.51.100.7:8080");
        assertThat(resolver.resolve(withPort)).isEqualTo("127.0.0.1");
    }

    @Test
    @DisplayName("Игнорирует X-Forwarded-For при пустом списке доверенных прокси")
    void ignoresForwardedHeaderWhenNoTrustedProxiesConfigured() {
        ClientIpResolver strictResolver = new ClientIpResolver(new AccessLogProperties(8388608, List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("X-Forwarded-For", "198.51.100.7");

        assertThat(strictResolver.resolve(request)).isEqualTo("127.0.0.1");
    }
}
