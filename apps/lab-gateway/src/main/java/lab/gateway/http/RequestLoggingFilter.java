package lab.gateway.http;

import lab.gateway.logging.DecisionLog;
import lab.gateway.logging.DecisionLog.Decision;
import lab.gateway.logging.DecisionLog.Kind;
import lab.gateway.runtime.RuntimeStateManager;
import lab.gateway.runtime.RuntimeStateManager.Admission;

import java.io.IOException;
import java.util.Collections;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {
    static final String REQUEST_ID = RequestLoggingFilter.class.getName() + ".requestId";
    static final String ROUTE = RequestLoggingFilter.class.getName() + ".route";
    private static final Logger ACCESS = LoggerFactory.getLogger("lab.access");

    private final RuntimeStateManager runtime;
    private final TomcatServletWebServerFactory factory;

    public RequestLoggingFilter(RuntimeStateManager runtime, TomcatServletWebServerFactory factory) {
        this.runtime = runtime;
        this.factory = factory;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath().isEmpty() ? request.getRequestURI() : request.getServletPath();
        return !path.equals("/api/v1") && !path.startsWith("/api/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var values = Collections.list(request.getHeaders("X-Request-Id"));
        String supplied = values.size() == 1 ? values.getFirst() : null;
        boolean valid = validId(supplied);
        String requestId = valid ? supplied : UUID.randomUUID().toString();
        request.setAttribute(REQUEST_ID, requestId);
        response.setHeader("X-Request-Id", requestId);
        String previous = MDC.get("trace_id");
        MDC.put("trace_id", requestId);
        long started = System.nanoTime();
        ShopRoute route = ShopRoute.of(request, factory);
        request.setAttribute(ROUTE, route);
        Admission admission = runtime.tryBegin(route);
        try {
            DecisionLog.record(requestId, "gateway.runtime", Kind.TECHNICAL,
                    admission.accepted() ? Decision.ALLOW : Decision.BLOCK, reason(admission));
            if (!admission.accepted()) {
                ProblemResponseWriter.write(response, requestId, 503, "UNAVAILABLE",
                        admission.decision() == RuntimeStateManager.AdmissionDecision.ROUTE_NOT_IN_RUN
                                ? "Route is not open in the current run" : "Run is not open");
                return;
            }
            DecisionLog.record(requestId, "http.request-id", Kind.TECHNICAL,
                    valid ? Decision.ALLOW : Decision.BLOCK,
                    valid ? "VALID_REQUEST_ID" : "INVALID_REQUEST_ID");
            if (!valid) {
                ProblemResponseWriter.write(response, requestId, 400, "INVALID_REQUEST", "X-Request-Id must be one UUID");
                return;
            }
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException failure) {
            if (response.isCommitted()) {
                throw failure;
            }
            response.reset();
            ProblemResponseWriter.write(response, requestId, 500, "INTERNAL_ERROR", "Request processing failed");
        } finally {
            runtime.finish(admission, null);
            ACCESS.atInfo()
                    .addKeyValue("service", "lab-gateway")
                    .addKeyValue("method", request.getMethod())
                    .addKeyValue("path", request.getRequestURI())
                    .addKeyValue("status", response.getStatus())
                    .addKeyValue("duration_ms", (System.nanoTime() - started) / 1_000_000.0)
                    .log("http_request");
            if (previous == null) {
                MDC.remove("trace_id");
            } else {
                MDC.put("trace_id", previous);
            }
        }
    }

    private static String reason(Admission admission) {
        return switch (admission.decision()) {
            case ADMITTED -> "RUN_OPEN";
            case WITHOUT_RUN -> "RUN_NOT_REQUIRED";
            case RUN_NOT_OPEN -> "RUN_NOT_OPEN";
            case ROUTE_NOT_IN_RUN -> "ROUTE_NOT_IN_RUN";
        };
    }

    private static boolean validId(String value) {
        if (value == null) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
