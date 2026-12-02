package lab.shop.runtime;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Настройки служебного Runtime API магазина.
 */
@Validated
@ConfigurationProperties(prefix = "app.runtime")
public record RuntimeProperties(
        @DefaultValue("") String serviceToken,
        @DefaultValue("false") boolean requireOpenRun,
        @DefaultValue("5s") Duration closeWaitTimeout
) {

    public RuntimeProperties {
        serviceToken = serviceToken == null ? "" : serviceToken;
        if (serviceToken.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("app.runtime.service-token не должен содержать пробелы");
        }
        if (closeWaitTimeout == null || closeWaitTimeout.isZero() || closeWaitTimeout.isNegative()) {
            throw new IllegalArgumentException("app.runtime.close-wait-timeout должен быть положительным");
        }
    }

    public boolean hasServiceToken() {
        return !serviceToken.isEmpty();
    }
}
