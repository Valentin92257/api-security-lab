package lab.control.runner;

import java.util.Objects;
import java.util.UUID;

/**
 * Минимальное доказательство одного checkout-запроса: requestId, статус, id заказа
 * из тела ответа и признак {@code Idempotency-Replayed} из заголовка.
 */
public record CheckoutObservation(UUID requestId, Integer status, StepOutcome outcome,
                                  Long orderId, Boolean replayed) {
    public CheckoutObservation {
        Objects.requireNonNull(requestId);
    }

    public static CheckoutObservation from(StepResponse response) {
        var result = response.result();
        Long orderId = null;
        if (result.outcome() == StepOutcome.RESPONSE && result.status() != null && result.status() == 201
                && response.body() != null) {
            var id = response.body().get("id");
            orderId = id == null || id.isNull() ? null : id.asLong();
        }
        return new CheckoutObservation(result.requestId(),
                result.outcome() == StepOutcome.RESPONSE ? result.status() : null,
                result.outcome(), orderId, response.idempotencyReplayed().orElse(null));
    }

    @Override
    public String toString() {
        return "CheckoutObservation[requestId=" + requestId + ", status=" + status
                + ", orderId=" + orderId + ", replayed=" + replayed + "]";
    }
}
