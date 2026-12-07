package lab.gateway.detector;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("lab.gateway.detector")
public record GatewayDetectorProperties(URI url, String token, Duration connectTimeout, Duration requestTimeout,
                                        int maxBatchSize, int queueCapacity, int maxRetries,
                                        Duration retryInitialDelay, Duration retryMaxDelay,
                                        List<String> trustedProxies) {
    public GatewayDetectorProperties {
        if (url == null || !("http".equals(url.getScheme()) || "https".equals(url.getScheme()))
                || url.getHost() == null || url.getRawUserInfo() != null || url.getRawQuery() != null
                || url.getRawFragment() != null) {
            throw new IllegalArgumentException("Detector url must be an HTTP origin without credentials or query");
        }
        token = token == null ? "" : token;
        if (token.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Detector token must not contain whitespace");
        }
        requirePositive(connectTimeout, "connectTimeout");
        requirePositive(requestTimeout, "requestTimeout");
        requirePositive(retryMaxDelay, "retryMaxDelay");
        if (retryInitialDelay == null || retryInitialDelay.isNegative() || retryInitialDelay.compareTo(retryMaxDelay) > 0) {
            throw new IllegalArgumentException("Detector retryInitialDelay must be between 0 and retryMaxDelay");
        }
        if (maxBatchSize < 1 || maxBatchSize > 100 || queueCapacity < 1 || maxRetries < 0) {
            throw new IllegalArgumentException("Detector batch size must be 1..100, queue positive, retries >= 0");
        }
        trustedProxies = trustedProxies == null ? List.of() : List.copyOf(trustedProxies);
    }

    @Override
    public String toString() {
        return "GatewayDetectorProperties[url=%s, token=%s, maxBatchSize=%d, queueCapacity=%d, maxRetries=%d]"
                .formatted(url, token.isEmpty() ? "<unset>" : "<set>", maxBatchSize, queueCapacity, maxRetries);
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException("Detector " + name + " must be positive");
        }
    }
}
