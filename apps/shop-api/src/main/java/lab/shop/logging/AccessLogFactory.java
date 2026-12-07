package lab.shop.logging;

import jakarta.servlet.http.HttpServletRequest;
import lab.contracts.detector.model.AccessLog;
import lab.contracts.json.ContractValidator;
import lab.contracts.logging.SecretMasker;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class AccessLogFactory {

    private final Clock clock;
    private final ClientIpResolver clientIpResolver;
    private final ContractValidator contractValidator;

    public AccessLog create(int sequence,
                            UUID requestId,
                            HttpServletRequest request,
                            String rawPathWithQuery,
                            @Nullable Long userId,
                            @Nullable String route,
                            int status,
                            long bytes,
                            long durationNanos,
                            @Nullable String reqHash) {
        OffsetDateTime time = clock.instant().atOffset(ZoneOffset.UTC);
        String remoteAddr = clientIpResolver.resolve(request);
        String method = normalizeMethod(request.getMethod());
        String maskedPath = SecretMasker.mask(rawPathWithQuery);
        String normalizedRoute = normalizeRoute(route);
        String rawUserAgent = request.getHeader("User-Agent");
        String maskedUserAgent = SecretMasker.mask(rawUserAgent);
        double requestTimeSeconds = Math.max(0.0, durationNanos / 1_000_000_000.0);

        AccessLog entry = new AccessLog()
                .sequence(sequence)
                .requestId(requestId)
                .time(time)
                .remoteAddr(remoteAddr)
                .user(userId)
                .method(method)
                .path(maskedPath)
                .route(normalizedRoute)
                .status(status)
                .bytes(Math.max(0L, bytes))
                .requestTime(requestTimeSeconds)
                .userAgent(maskedUserAgent)
                .reqHash(reqHash);

        return contractValidator.validateObject(entry);
    }

    private static String normalizeMethod(@Nullable String method) {
        if (method == null || method.isBlank()) {
            return "GET";
        }
        return method.toUpperCase(Locale.ROOT);
    }

    private static @Nullable String normalizeRoute(@Nullable String route) {
        if (route == null || !route.startsWith("/")) {
            return null;
        }
        return route;
    }
}
