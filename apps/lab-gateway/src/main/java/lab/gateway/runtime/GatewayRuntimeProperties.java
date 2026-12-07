package lab.gateway.runtime;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("lab.gateway.runtime")
public record GatewayRuntimeProperties(String serviceToken, boolean requireOpenRun, Duration closeWaitTimeout) {
    public GatewayRuntimeProperties {
        serviceToken = serviceToken == null ? "" : serviceToken;
        if (serviceToken.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Runtime service token must not contain whitespace");
        }
        if (closeWaitTimeout == null || closeWaitTimeout.isNegative() || closeWaitTimeout.isZero()) {
            throw new IllegalArgumentException("Runtime closeWaitTimeout must be positive");
        }
    }

    @Override
    public String toString() {
        return "GatewayRuntimeProperties[serviceToken=%s, requireOpenRun=%s, closeWaitTimeout=%s]"
                .formatted(serviceToken.isEmpty() ? "<unset>" : "<set>", requireOpenRun, closeWaitTimeout);
    }
}
