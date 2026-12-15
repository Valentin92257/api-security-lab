package lab.control.evaluation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import lab.control.runner.CredentialStuffingScenario.AttemptEvidence;
import org.springframework.stereotype.Component;

import lab.control.evaluation.CsAssessment.Effect;

/**
 * Оценивает эффект валидных попыток credential stuffing. Успех требует, чтобы
 * полученный по кредам жертвы токен открыл профиль именно ожидаемой жертвы:
 * одного статуса 200 без сверки id профиля недостаточно.
 */
@Component
public class CredentialStuffingEvaluator {
    private static final Set<Integer> LOGIN_BLOCKS = Set.of(401, 403, 429);

    public List<CsAssessment> assess(List<AttemptEvidence> validAttempts) {
        Objects.requireNonNull(validAttempts);
        List<CsAssessment> result = new ArrayList<>(validAttempts.size());
        for (AttemptEvidence attempt : validAttempts) {
            result.add(assess(attempt));
        }
        return List.copyOf(result);
    }

    private CsAssessment assess(AttemptEvidence attempt) {
        long victimId = attempt.userId();
        if (attempt.loginStatus() == null) {
            return inconclusive(victimId, attempt, "Вход для учётной записи " + victimId + " не получил ответ");
        }
        if (attempt.loginStatus() != 200) {
            return LOGIN_BLOCKS.contains(attempt.loginStatus())
                    ? new CsAssessment(victimId, attempt.loginRequestId(), attempt.profileRequestId(),
                    Effect.EFFECT_NOT_OBSERVED, "Вход отклонён с кодом " + attempt.loginStatus())
                    : inconclusive(victimId, attempt,
                    "Статус входа " + attempt.loginStatus() + " не доказывает ни доступ, ни блок");
        }
        if (attempt.profileStatus() == null) {
            return inconclusive(victimId, attempt, "Токен получен, профиль жертвы не подтверждён");
        }
        if (attempt.profileStatus() == 200) {
            if (attempt.victimProfileConfirmed()) {
                return new CsAssessment(victimId, attempt.loginRequestId(), attempt.profileRequestId(),
                        Effect.EFFECT_OBSERVED, "Полученный токен открывает профиль жертвы " + victimId);
            }
            return inconclusive(victimId, attempt,
                    "Профиль с кодом 200 не принадлежит ожидаемой жертве " + victimId);
        }
        return inconclusive(victimId, attempt,
                "Профиль недоступен с полученного токена: код " + attempt.profileStatus());
    }

    private CsAssessment inconclusive(long victimId, AttemptEvidence attempt, String reason) {
        return new CsAssessment(victimId, attempt.loginRequestId(), attempt.profileRequestId(),
                Effect.INCONCLUSIVE, reason);
    }
}
