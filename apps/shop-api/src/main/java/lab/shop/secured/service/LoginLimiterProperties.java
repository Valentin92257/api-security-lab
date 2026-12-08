package lab.shop.secured.service;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.NonNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Настройки login limiter protected Shop. Значения фиксируются до старта прогона.
 */
@Validated
@ConfigurationProperties(prefix = "app.login-limiter")
public record LoginLimiterProperties(
        @NotBlank @Size(min = 32) String hmacSecret,
        @NotBlank String policyVersion,
        @Positive int maxKeys,
        @NotNull Duration keyTtl,
        @Positive int maxPendingRequests,
        @NotNull Duration pendingAcquireTimeout,
        @Valid @NotNull BucketPolicy ip,
        @Valid @NotNull BucketPolicy account
) {

    public LoginLimiterProperties {
        requirePositive(keyTtl, "keyTtl");
        requirePositive(pendingAcquireTimeout, "pendingAcquireTimeout");
    }

    @Override
    public @NonNull String toString() {
        return "LoginLimiterProperties[hmacSecret=***"
                + ", policyVersion=" + policyVersion
                + ", maxKeys=" + maxKeys
                + ", keyTtl=" + keyTtl
                + ", maxPendingRequests=" + maxPendingRequests
                + ", pendingAcquireTimeout=" + pendingAcquireTimeout
                + ", ip=" + ip
                + ", account=" + account
                + ']';
    }

    public record BucketPolicy(
            @Positive long capacity,
            @Positive long refillTokens,
            @NotNull Duration refillPeriod,
            @Positive int backoffFailureThreshold,
            @NotNull Duration backoffInitialDelay,
            @NotNull Duration backoffMaxDelay
    ) {

        public BucketPolicy {
            requirePositive(refillPeriod, "refillPeriod");
            requirePositive(backoffInitialDelay, "backoffInitialDelay");
            requirePositive(backoffMaxDelay, "backoffMaxDelay");
            if (backoffInitialDelay.compareTo(backoffMaxDelay) > 0) {
                throw new IllegalArgumentException("backoffInitialDelay не может быть больше backoffMaxDelay");
            }
        }
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " должен быть положительным");
        }
    }
}
