package lab.gateway.http;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;

/**
 * Fixed backend of a listener: the main port serves the vulnerable Shop, the additional port the protected one.
 * The route never depends on Host, query or client headers.
 */
public enum ShopRoute {
    VULNERABLE,
    PROTECTED;

    static ShopRoute of(HttpServletRequest request, TomcatServletWebServerFactory factory) {
        boolean additional = factory.getAdditionalConnectors().stream()
                .anyMatch(connector -> connector.getLocalPort() == request.getLocalPort());
        return additional ? PROTECTED : VULNERABLE;
    }
}
