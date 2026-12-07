package lab.gateway.http;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;

public enum ShopRoute {
    VULNERABLE,
    PROTECTED;

    static ShopRoute of(HttpServletRequest request, TomcatServletWebServerFactory factory) {
        boolean additional = factory.getAdditionalConnectors().stream()
                .anyMatch(connector -> connector.getLocalPort() == request.getLocalPort());
        return additional ? PROTECTED : VULNERABLE;
    }
}
