package lab.shop.logging;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;

/**
 * Настройки доставки итоговых access-логов в сервис Detector.
 */
@Validated
@ConfigurationProperties(prefix = "app.detector")
public record DetectorProperties(
        @NotNull @DefaultValue("http://lab-detector:8080") URI url,
        @DefaultValue("") String shopToken,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration requestTimeout,
        @Min(1) @Max(100) @DefaultValue("100") int maxBatchSize,
        @Positive @DefaultValue("10000") int queueCapacity,
        @Min(0) @DefaultValue("5") int maxRetries,
        @DefaultValue("100ms") Duration retryInitialDelay,
        @DefaultValue("2s") Duration retryMaxDelay
) {

    public DetectorProperties {
        if (url != null && (!url.isAbsolute() || url.getHost() == null || url.getUserInfo() != null
                || url.getRawQuery() != null || url.getRawFragment() != null
                || (!"http".equalsIgnoreCase(url.getScheme()) && !"https".equalsIgnoreCase(url.getScheme())))) {
            throw new IllegalArgumentException(
                    "app.detector.url должен быть абсолютным HTTP/HTTPS URI без userinfo, query и fragment");
        }
        shopToken = shopToken == null ? "" : shopToken;
        if (shopToken.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("app.detector.shop-token не должен содержать пробелы");
        }
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("app.detector.connect-timeout должен быть положительным");
        }
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("app.detector.request-timeout должен быть положительным");
        }
        if (retryInitialDelay == null || retryInitialDelay.isNegative()) {
            throw new IllegalArgumentException("app.detector.retry-initial-delay не может быть отрицательным");
        }
        if (retryMaxDelay == null || retryMaxDelay.isZero() || retryMaxDelay.isNegative()) {
            throw new IllegalArgumentException("app.detector.retry-max-delay должен быть положительным");
        }
        if (retryInitialDelay.compareTo(retryMaxDelay) > 0) {
            throw new IllegalArgumentException(
                    "app.detector.retry-initial-delay не может превышать app.detector.retry-max-delay");
        }
    }

    public boolean hasShopToken() {
        return !shopToken.isEmpty();
    }
}
