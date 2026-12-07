package lab.shop.runtime;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Фильтр проверки служебного токена {@code ServiceBearer} для {@code /internal/v1/**}.
 * Не помечается {@code @Component}, чтобы не регистрироваться глобально вне цепочки Runtime API.
 */
public class RuntimeServiceAccessFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID = RuntimeServiceAccessFilter.class.getName() + ".requestId";

    private final byte[] expectedToken;

    public RuntimeServiceAccessFilter(RuntimeProperties properties) {
        this.expectedToken = properties.hasServiceToken()
                ? properties.serviceToken().getBytes(StandardCharsets.UTF_8)
                : new byte[0];
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain)
            throws ServletException, IOException {
        String requestId = resolveRequestId(request).toString();
        request.setAttribute(REQUEST_ID, requestId);
        response.setHeader("X-Request-Id", requestId);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        String previousTraceId = MDC.get("trace_id");
        MDC.put("trace_id", requestId);

        try {
            if (isAuthorized(request)) {
                UsernamePasswordAuthenticationToken auth = UsernamePasswordAuthenticationToken.authenticated(
                        "runtime-control",
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_RUNTIME"))
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
            }
            chain.doFilter(request, response);
        } finally {
            if (previousTraceId == null) {
                MDC.remove("trace_id");
            } else {
                MDC.put("trace_id", previousTraceId);
            }
        }
    }

    private boolean isAuthorized(HttpServletRequest request) {
        if (expectedToken.length == 0) {
            return false;
        }
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (headers.size() != 1) {
            return false;
        }
        String[] parts = headers.getFirst().split(" +", 2);
        if (parts.length != 2 || !parts[0].equalsIgnoreCase("Bearer")) {
            return false;
        }
        byte[] candidate = parts[1].getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedToken, candidate);
    }

    private static UUID resolveRequestId(HttpServletRequest request) {
        List<String> values = Collections.list(request.getHeaders("X-Request-Id"));
        if (values.size() == 1) {
            String supplied = values.getFirst();
            try {
                UUID parsed = UUID.fromString(supplied);
                if (parsed.toString().equalsIgnoreCase(supplied)) {
                    return parsed;
                }
            } catch (IllegalArgumentException _) {
                // Игнорируем некорректный заголовок и создаём технический UUID.
            }
        }
        return UUID.randomUUID();
    }
}
