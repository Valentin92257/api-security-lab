package lab.gateway.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lab.gateway.http.ProblemResponseWriter;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RuntimeAccessFilter extends OncePerRequestFilter {
    static final String REQUEST_ID = RuntimeAccessFilter.class.getName() + ".requestId";
    private static final String BASE_PATH = "/internal/v1";

    private final byte[] token;

    RuntimeAccessFilter(GatewayRuntimeProperties properties) {
        token = properties.serviceToken().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.equals(BASE_PATH) && !path.startsWith(BASE_PATH + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = requestId(request);
        request.setAttribute(REQUEST_ID, requestId);
        response.setHeader("X-Request-Id", requestId);
        response.setHeader("Cache-Control", "no-store");
        String previous = MDC.get("trace_id");
        MDC.put("trace_id", requestId);
        try {
            if (!authorized(request)) {
                response.setHeader("WWW-Authenticate", "Bearer");
                ProblemResponseWriter.write(response, requestId, 401, "UNAUTHORIZED", "Service bearer is required");
                return;
            }
            chain.doFilter(request, response);
        } finally {
            if (previous == null) {
                MDC.remove("trace_id");
            } else {
                MDC.put("trace_id", previous);
            }
        }
    }

    private boolean authorized(HttpServletRequest request) {
        var headers = Collections.list(request.getHeaders("Authorization"));
        if (token.length == 0 || headers.size() != 1) {
            return false;
        }
        String[] parts = headers.getFirst().split(" ", 2);
        return parts.length == 2 && parts[0].equalsIgnoreCase("Bearer")
                && MessageDigest.isEqual(token, parts[1].getBytes(StandardCharsets.UTF_8));
    }

    private static String requestId(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders("X-Request-Id"));
        if (values.size() == 1) {
            try {
                String supplied = values.getFirst();
                if (UUID.fromString(supplied).toString().equalsIgnoreCase(supplied)) {
                    return supplied;
                }
            } catch (IllegalArgumentException invalid) {
                return UUID.randomUUID().toString();
            }
        }
        return UUID.randomUUID().toString();
    }
}
