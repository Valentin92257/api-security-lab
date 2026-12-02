package lab.shop.logging;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.Collections;
import java.util.List;

@Component
public class ClientIpResolver {

    private static final int MIN_IP_LENGTH = 2;
    private static final int MAX_IP_LENGTH = 45;
    private static final String FALLBACK_IP = "0.0.0.0";

    private final List<IpAddressMatcher> trustedProxies;

    public ClientIpResolver(AccessLogProperties properties) {
        this.trustedProxies = properties.trustedProxies().stream()
                .map(String::trim)
                .filter(entry -> !entry.isEmpty())
                .map(IpAddressMatcher::new)
                .toList();
    }

    public String resolve(HttpServletRequest request) {
        String remoteAddr = normalize(request.getRemoteAddr());
        if (isTrustedProxy(remoteAddr)) {
            String forwarded = extractSingleForwardedIp(request);
            if (forwarded != null) {
                return forwarded;
            }
        }
        return remoteAddr != null ? remoteAddr : FALLBACK_IP;
    }

    private boolean isTrustedProxy(String remoteAddr) {
        if (remoteAddr == null || trustedProxies.isEmpty() || !isIpLiteral(remoteAddr)) {
            return false;
        }
        return trustedProxies.stream()
                .anyMatch(matcher -> matcher.matches(remoteAddr));
    }

    private static String extractSingleForwardedIp(HttpServletRequest request) {
        List<String> headers = Collections.list(request.getHeaders("X-Forwarded-For"));
        if (headers.size() != 1) {
            return null;
        }
        String raw = headers.getFirst();
        if (raw == null || raw.contains(",")) {
            return null;
        }
        String candidate = normalize(raw);
        return candidate != null && isIpLiteral(candidate) ? candidate : null;
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() < MIN_IP_LENGTH || trimmed.length() > MAX_IP_LENGTH) {
            return null;
        }
        return trimmed;
    }

    private static boolean isIpLiteral(String candidate) {
        try {
            return InetAddress.ofLiteral(candidate) != null;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }
}
