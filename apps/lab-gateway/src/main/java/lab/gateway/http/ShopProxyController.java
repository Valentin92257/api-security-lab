package lab.gateway.http;

import lab.gateway.jwt.JwtRejection;
import lab.gateway.jwt.JwtVerifier;
import lab.gateway.logging.DecisionLog;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import static lab.contracts.runtime.model.GatewayDecision.KindEnum.SECURITY;
import static lab.contracts.runtime.model.GatewayDecision.KindEnum.TECHNICAL;
import static lab.gateway.logging.DecisionLog.Decision.ALLOW;
import static lab.gateway.logging.DecisionLog.Decision.BLOCK;

@RestController
class ShopProxyController {
    private final GatewayProxyProperties properties;
    private final CloseableHttpClient client;
    private final ScheduledExecutorService deadlines;
    private final JwtVerifier jwt;

    ShopProxyController(GatewayProxyProperties properties, CloseableHttpClient client,
                        ScheduledExecutorService deadlines, JwtVerifier jwt) {
        this.properties = properties;
        this.client = client;
        this.deadlines = deadlines;
        this.jwt = jwt;
    }

    @RequestMapping({"/api/v1", "/api/v1/**"})
    void proxy(HttpServletRequest incoming, HttpServletResponse outgoing) throws IOException {
        String requestId = (String) incoming.getAttribute(RequestLoggingFilter.REQUEST_ID);
        ShopRoute route = (ShopRoute) incoming.getAttribute(RequestLoggingFilter.ROUTE);
        DecisionLog decisions = (DecisionLog) incoming.getAttribute(RequestLoggingFilter.DECISIONS);
        decisions.record("gateway.route", TECHNICAL, ALLOW, route.name() + "_ROUTE");
        if (route == ShopRoute.PROTECTED && !verifyToken(incoming, outgoing, requestId, decisions)) {
            return;
        }
        byte[] body = incoming.getInputStream().readNBytes(properties.maxBodyBytes() + 1);
        boolean bodyAllowed = body.length <= properties.maxBodyBytes();
        decisions.record("gateway.request-size", TECHNICAL,
                bodyAllowed ? ALLOW : BLOCK,
                bodyAllowed ? "WITHIN_REQUEST_LIMIT" : "REQUEST_LIMIT_EXCEEDED");
        if (!bodyAllowed) {
            ProblemResponseWriter.write(outgoing, requestId, 413, "INVALID_REQUEST", "Request body exceeds transport limit");
            return;
        }
        incoming.setAttribute(RequestLoggingFilter.REQ_HASH, requestHash(incoming, body));
        ProxyResponse result;
        try {
            result = exchange(createRequest(incoming, route, requestId, body), decisions);
        } catch (SocketTimeoutException timeout) {
            ProblemResponseWriter.write(outgoing, requestId, 504, "UNAVAILABLE", "Upstream timed out");
            return;
        } catch (IOException failure) {
            ProblemResponseWriter.write(outgoing, requestId, 502, "UNAVAILABLE", "Upstream is unavailable");
            return;
        }
        writeResponse(incoming, outgoing, result);
    }

    @RequestMapping(value = {"/api/v1", "/api/v1/**"}, method = RequestMethod.OPTIONS)
    void proxyOptions(HttpServletRequest incoming, HttpServletResponse outgoing) throws IOException {
        proxy(incoming, outgoing);
    }

    private boolean verifyToken(HttpServletRequest incoming, HttpServletResponse outgoing, String requestId,
                                DecisionLog decisions) throws IOException {
        boolean tokenRequired = jwt.requiresToken(incoming.getRequestURI());
        Optional<JwtRejection> rejection = tokenRequired
                ? jwt.verify(Collections.list(incoming.getHeaders("Authorization"))) : Optional.empty();
        decisions.record("gateway.jwt", SECURITY,
                rejection.isPresent() ? BLOCK : ALLOW,
                rejection.map(JwtRejection::name).orElse(tokenRequired ? "VALID_TOKEN" : "PUBLIC_ROUTE"));
        if (rejection.isPresent()) {
            outgoing.setHeader("WWW-Authenticate", "Bearer");
            ProblemResponseWriter.write(outgoing, requestId, 401, "UNAUTHORIZED", "Bearer token is missing or invalid");
            return false;
        }
        return true;
    }

    private static String requestHash(HttpServletRequest incoming, byte[] body) {
        String query = incoming.getQueryString();
        String head = incoming.getMethod() + "\n" + incoming.getRequestURI() + (query == null ? "" : "?" + query) + "\n";
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(head.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest(body));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private HttpUriRequestBase createRequest(HttpServletRequest incoming, ShopRoute route, String requestId,
                                             byte[] body) {
        String origin = properties.upstream(route).toString().replaceAll("/$", "");
        String query = incoming.getQueryString();
        URI target = URI.create(origin + incoming.getRequestURI() + (query == null ? "" : "?" + query));
        var request = new HttpUriRequestBase(incoming.getMethod(), target);
        ProxyHeaders.copyRequest(incoming, request);
        request.setHeader("X-Request-Id", requestId);
        if (body.length > 0 || incoming.getContentLengthLong() >= 0) {
            request.setEntity(new ByteArrayEntity(body, null));
        }
        return request;
    }

    private ProxyResponse exchange(HttpUriRequestBase request, DecisionLog decisions) throws IOException {
        var expired = new AtomicBoolean();
        var deadline = deadlines.schedule(() -> {
            expired.set(true);
            request.cancel();
        }, properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
        try {
            var result = client.execute(request, response -> {
                decisions.shopResponded(response.getCode());
                byte[] body = response.getEntity() == null ? new byte[0]
                        : response.getEntity().getContent().readNBytes(properties.maxBodyBytes() + 1);
                if (body.length > properties.maxBodyBytes()) {
                    request.cancel();
                    throw new IOException("Upstream response exceeds transport limit");
                }
                return new ProxyResponse(response.getCode(), response.getHeaders(), body);
            });
            if (expired.get()) {
                throw new SocketTimeoutException("Upstream timed out");
            }
            return result;
        } catch (IOException failure) {
            if (expired.get() || failure instanceof ConnectionRequestTimeoutException) {
                var timeout = new SocketTimeoutException("Upstream timed out");
                timeout.initCause(failure);
                throw timeout;
            }
            throw failure;
        } finally {
            deadline.cancel(false);
        }
    }

    private void writeResponse(HttpServletRequest incoming, HttpServletResponse outgoing, ProxyResponse result)
            throws IOException {
        boolean head = incoming.getMethod().equals("HEAD");
        outgoing.setStatus(result.status());
        ProxyHeaders.copyResponse(result.headers(), outgoing, head || result.status() == 304);
        if (!head && result.status() != 204 && result.status() != 304) {
            outgoing.getOutputStream().write(result.body());
        }
    }

    private record ProxyResponse(int status, Header[] headers, byte[] body) {
    }
}
