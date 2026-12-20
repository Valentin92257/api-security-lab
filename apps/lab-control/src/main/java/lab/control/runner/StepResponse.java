package lab.control.runner;

import java.net.http.HttpHeaders;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

public record StepResponse(StepResult result, JsonNode body, HttpHeaders headers) {
    public StepResponse {
        Objects.requireNonNull(result);
    }

    public StepResponse(StepResult result, JsonNode body) {
        this(result, body, null);
    }

    /**
     * Значение булевского заголовка ответа {@code Idempotency-Replayed}, если он был получен.
     */
    public Optional<Boolean> idempotencyReplayed() {
        if (headers == null) {
            return Optional.empty();
        }
        return headers.firstValue("Idempotency-Replayed").map(value ->
                Boolean.parseBoolean(value.toLowerCase(Locale.ROOT)));
    }

    @Override
    public String toString() {
        return "StepResponse[result=" + result + "]";
    }
}
