package lab.shop.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lab.contracts.detector.model.AccessLog;
import lab.contracts.json.ContractValidationException;
import lab.shop.api.security.AuthUtils;
import lab.shop.logging.AccessLogFactory;
import lab.shop.logging.AccessLogProperties;
import lab.shop.logging.DecisionLog;
import lab.shop.logging.DecisionLog.Decision;
import lab.shop.logging.DecisionLog.Kind;
import lab.shop.logging.DetectorLogShipper;
import lab.shop.runtime.RuntimeStateManager;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class RequestLoggingFilter extends OncePerRequestFilter {

    static final String REQUEST_ID = RequestLoggingFilter.class.getName() + ".requestId";
    private static final Logger ACCESS = LoggerFactory.getLogger("lab.access");

    private final RuntimeStateManager runtimeStateManager;
    private final AccessLogFactory accessLogFactory;
    private final AccessLogProperties accessLogProperties;
    private final DetectorLogShipper detectorLogShipper;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath().isEmpty() ? request.getRequestURI() : request.getServletPath();
        return !path.equals("/api/v1") && !path.startsWith("/api/v1/");
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain)
            throws ServletException, IOException {
        List<String> values = Collections.list(request.getHeaders("X-Request-Id"));
        String supplied = values.size() == 1 ? values.getFirst() : null;
        boolean valid = validId(supplied);
        String requestId = valid ? supplied : UUID.randomUUID().toString();
        request.setAttribute(REQUEST_ID, requestId);
        response.setHeader("X-Request-Id", requestId);
        String previous = MDC.get("trace_id");
        MDC.put("trace_id", requestId);
        long started = System.nanoTime();

        RuntimeStateManager.Admission admission = runtimeStateManager.tryBeginRequest();
        RuntimeStateManager.RunSession session = admission.session();
        HashingHttpServletRequestWrapper hashingRequest = session != null
                ? new HashingHttpServletRequestWrapper(request, accessLogProperties.maxBodyBytes()) : null;
        CountingHttpServletResponseWrapper countingResponse = session != null
                ? new CountingHttpServletResponseWrapper(response) : null;
        HttpServletRequest activeRequest = hashingRequest != null ? hashingRequest : request;
        HttpServletResponse activeResponse = countingResponse != null ? countingResponse : response;

        try {
            if (admission.decision() == RuntimeStateManager.AdmissionDecision.REJECTED) {
                ProblemResponseWriter.write(activeResponse, requestId, 503, "UNAVAILABLE", "Run is not open");
                return;
            }
            DecisionLog.record(requestId, "http.request-id", Kind.TECHNICAL,
                    valid ? Decision.ALLOW : Decision.BLOCK,
                    valid ? "VALID_REQUEST_ID" : "INVALID_REQUEST_ID");
            if (!valid) {
                ProblemResponseWriter.write(activeResponse, requestId, 400, "INVALID_REQUEST",
                        "X-Request-Id must be one UUID");
                return;
            }
            chain.doFilter(activeRequest, activeResponse);
        } catch (ServletException | IOException | RuntimeException failure) {
            if (activeResponse.isCommitted()) {
                throw failure;
            }
            activeResponse.reset();
            ProblemResponseWriter.write(activeResponse, requestId, 500, "INTERNAL_ERROR",
                    "Request processing failed");
        } finally {
            long durationNanos = System.nanoTime() - started;
            if (session != null) {
                shipAccessLog(session, requestId, hashingRequest, countingResponse, durationNanos);
            }
            ACCESS.atInfo()
                    .addKeyValue("service", "shop-api")
                    .addKeyValue("method", request.getMethod())
                    .addKeyValue("path", request.getRequestURI())
                    .addKeyValue("status", activeResponse.getStatus())
                    .addKeyValue("duration_ms", durationNanos / 1_000_000.0)
                    .log("http_request");
            if (previous == null) {
                MDC.remove("trace_id");
            } else {
                MDC.put("trace_id", previous);
            }
        }
    }

    private void shipAccessLog(RuntimeStateManager.RunSession session,
                               String requestId,
                               HashingHttpServletRequestWrapper request,
                               CountingHttpServletResponseWrapper response,
                               long durationNanos) {
        try {
            int sequence = runtimeStateManager.allocateSequence(session);
            if (sequence > 0) {
                Long userId = request.getAttribute(AuthUtils.USER_ID_ATTRIBUTE) instanceof Long id
                        ? id : AuthUtils.getOptUserId().orElse(null);
                String route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern
                        ? pattern : null;
                AccessLog entry = accessLogFactory.create(
                        sequence,
                        UUID.fromString(requestId),
                        request,
                        request.rawPathWithQuery(),
                        userId,
                        route,
                        response.getStatus(),
                        response.bytesWritten(),
                        durationNanos,
                        request.finishAndGetHash()
                );
                detectorLogShipper.enqueue(session.runId(), entry, runtimeStateManager.deliveryListener());
            }
        } catch (ContractValidationException _) {
            runtimeStateManager.deliveryListener()
                    .onError(session.runId(), "Итоговая запись AccessLog не соответствует контракту");
        } catch (RuntimeException _) {
            runtimeStateManager.deliveryListener()
                    .onError(session.runId(), "Не удалось сформировать итоговую запись AccessLog");
        } finally {
            runtimeStateManager.endRequest(session);
        }
    }

    private static boolean validId(@Nullable String value) {
        if (value == null) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException _) {
            return false;
        }
    }
}
