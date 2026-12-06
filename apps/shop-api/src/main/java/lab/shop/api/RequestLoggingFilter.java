package lab.shop.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lab.contracts.detector.model.AccessLog;
import lab.shop.api.security.AuthUtils;
import lab.shop.logging.AccessLogFactory;
import lab.shop.logging.AccessLogProperties;
import lab.shop.logging.DecisionLog;
import lab.shop.logging.DecisionLog.Decision;
import lab.shop.logging.DecisionLog.Kind;
import lab.shop.logging.DetectorLogShipper;
import lab.shop.runtime.RuntimeStateManager;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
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
public class RequestLoggingFilter extends OncePerRequestFilter {

    static final String REQUEST_ID = RequestLoggingFilter.class.getName() + ".requestId";
    private static final Logger ACCESS = LoggerFactory.getLogger("lab.access");

    private final RuntimeStateManager runtimeStateManager;
    private final AccessLogFactory accessLogFactory;
    private final AccessLogProperties accessLogProperties;
    private final DetectorLogShipper detectorLogShipper;
    private final String basePath;
    private final DetectorLogShipper.DeliveryListener deliveryListener;

    public RequestLoggingFilter(RuntimeStateManager runtimeStateManager,
                                AccessLogFactory accessLogFactory,
                                AccessLogProperties accessLogProperties,
                                DetectorLogShipper detectorLogShipper,
                                @Value("${openapi.shop.base-path:/api/v1}") String basePath) {
        this.runtimeStateManager = runtimeStateManager;
        this.accessLogFactory = accessLogFactory;
        this.accessLogProperties = accessLogProperties;
        this.detectorLogShipper = detectorLogShipper;
        this.basePath = basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
        this.deliveryListener = new DetectorLogShipper.DeliveryListener() {
            @Override
            public void onDelivered(UUID runId, int count) {
                runtimeStateManager.onLogDelivered(runId, count);
            }

            @Override
            public void onError(UUID runId, String safeReason) {
                runtimeStateManager.onLogError(runId, safeReason);
            }
        };
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath().isEmpty() ? request.getRequestURI() : request.getServletPath();
        return !path.equals(basePath) && !path.startsWith(basePath + "/");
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

        RuntimeStateManager.Admission admission = null;
        RuntimeStateManager.RunSession session = null;
        HashingHttpServletRequestWrapper hashingRequest = null;
        CountingHttpServletResponseWrapper countingResponse = null;
        HttpServletResponse activeResponse = response;

        try {
            admission = runtimeStateManager.tryBeginRequest();
            session = admission.session();
            if (admission.decision() == RuntimeStateManager.AdmissionDecision.REJECTED) {
                ProblemResponseWriter.write(activeResponse, requestId, 503, "UNAVAILABLE", "Run is not open");
                return;
            }
            HttpServletRequest activeRequest = request;
            if (session != null) {
                hashingRequest = new HashingHttpServletRequestWrapper(request, accessLogProperties.maxBodyBytes());
                countingResponse = new CountingHttpServletResponseWrapper(response);
                activeRequest = hashingRequest;
                activeResponse = countingResponse;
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
            if (admission != null) {
                if (session != null && hashingRequest != null && countingResponse != null) {
                    RuntimeStateManager.RunSession activeSession = session;
                    HashingHttpServletRequestWrapper wrappedRequest = hashingRequest;
                    CountingHttpServletResponseWrapper wrappedResponse = countingResponse;
                    runtimeStateManager.finishRequest(admission, sequence -> publishAccessLog(
                            activeSession, sequence, requestId, wrappedRequest, wrappedResponse, durationNanos));
                } else if (session != null) {
                    runtimeStateManager.finishRequest(admission, _ -> {
                        throw new IllegalStateException("Не удалось инициализировать обёртки запроса и ответа");
                    });
                } else {
                    runtimeStateManager.finishRequest(admission, _ -> {
                    });
                }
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

    private void publishAccessLog(RuntimeStateManager.RunSession session,
                                  int sequence,
                                  String requestId,
                                  HashingHttpServletRequestWrapper request,
                                  CountingHttpServletResponseWrapper response,
                                  long durationNanos) {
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
        detectorLogShipper.enqueue(session.runId(), entry, deliveryListener);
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
