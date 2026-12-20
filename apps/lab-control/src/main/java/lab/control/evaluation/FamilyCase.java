package lab.control.evaluation;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Оцененный case семейства атак: effect, связь с requestIds и reason для отчёта.
 * Правила эффекта остаются в evaluators; сборкой ответа отчёта занимается presenter.
 */
public record FamilyCase(
        String caseId,
        String episodeId,
        String family,
        boolean attack,
        Effect effect,
        List<UUID> requestIds,
        String reason
) {
    public enum Effect {
        EFFECT_OBSERVED,
        EFFECT_NOT_OBSERVED,
        INCONCLUSIVE
    }

    public FamilyCase {
        Objects.requireNonNull(caseId);
        Objects.requireNonNull(episodeId);
        Objects.requireNonNull(family);
        Objects.requireNonNull(effect);
        Objects.requireNonNull(reason);
        requestIds = List.copyOf(requestIds);
    }
}
