package lab.control.evaluation;

import java.util.UUID;

/**
 * Итог проверки одной валидной попытки credential stuffing: подтверждён ли
 * доступ к профилю ожидаемой жертвы.
 */
public record CsAssessment(long victimId, UUID loginRequestId, UUID profileRequestId,
                           Effect effect, String reason) {
    public enum Effect {
        EFFECT_OBSERVED,
        EFFECT_NOT_OBSERVED,
        INCONCLUSIVE
    }
}
