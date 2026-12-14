package lab.shop.secured.service;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoginLimiterPropertiesTest {

    private static ValidatorFactory validatorFactory;
    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        validatorFactory.close();
    }

    @Test
    @DisplayName("Корректная конфигурация не имеет нарушений")
    void validConfigurationHasNoViolations() {
        LoginLimiterProperties properties = properties("secret-at-least-32-characters-long!!");

        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    @DisplayName("Секрет HMAC короче 32 символов отклоняется")
    void shortSecretIsRejected() {
        LoginLimiterProperties properties = properties("short");

        assertThat(validator.validate(properties))
                .anyMatch(violation -> violation.getPropertyPath().toString().equals("hmacSecret"));
    }

    @Test
    @DisplayName("Нулевые capacity, maxKeys и maxPendingRequests отклоняются")
    void nonPositiveLimitsAreRejected() {
        LoginLimiterProperties properties = new LoginLimiterProperties(
                "secret-at-least-32-characters-long!!", "login-limit-v1",
                0, Duration.ofMinutes(10), 0, Duration.ofMillis(50),
                bucket(0, 1, Duration.ofMinutes(1), 8, Duration.ofSeconds(2), Duration.ofSeconds(60)),
                bucket(5, 5, Duration.ofMinutes(1), 3, Duration.ofSeconds(2), Duration.ofSeconds(60)));

        assertThat(validator.validate(properties))
                .extracting(violation -> violation.getPropertyPath().toString())
                .contains("maxKeys", "maxPendingRequests", "ip.capacity");
    }

    @Test
    @DisplayName("Нулевой keyTtl отклоняется")
    void zeroKeyTtlIsRejected() {
        assertThatThrownBy(() -> new LoginLimiterProperties(
                "secret-at-least-32-characters-long!!", "login-limit-v1",
                10, Duration.ZERO, 64, Duration.ofMillis(50),
                bucket(10, 10, Duration.ofMinutes(1), 8, Duration.ofSeconds(2), Duration.ofSeconds(60)),
                bucket(5, 5, Duration.ofMinutes(1), 3, Duration.ofSeconds(2), Duration.ofSeconds(60))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Начальная задержка backoff больше максимальной отклоняется")
    void backoffInitialDelayGreaterThanMaxIsRejected() {
        assertThatThrownBy(() -> bucket(10, 10, Duration.ofMinutes(1), 8, Duration.ofSeconds(10), Duration.ofSeconds(2)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static LoginLimiterProperties properties(String secret) {
        return new LoginLimiterProperties(
                secret, "login-limit-v1",
                10_000, Duration.ofMinutes(10), 64, Duration.ofMillis(50),
                bucket(10, 10, Duration.ofMinutes(1), 8, Duration.ofSeconds(2), Duration.ofSeconds(60)),
                bucket(5, 5, Duration.ofMinutes(1), 3,
                        Duration.ofSeconds(2), Duration.ofSeconds(60)));
    }

    private static LoginLimiterProperties.BucketPolicy bucket(long capacity,
                                                              long refillTokens,
                                                              Duration refillPeriod,
                                                              int threshold,
                                                              Duration initialDelay,
                                                              Duration maxDelay) {
        return new LoginLimiterProperties.BucketPolicy(
                capacity, refillTokens, refillPeriod, threshold, initialDelay, maxDelay);
    }
}
