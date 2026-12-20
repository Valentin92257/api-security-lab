package lab.control.evaluation;

import lab.control.runner.InjectionScenario.InjectionPlan;
import lab.control.runner.InjectionScenario.InjectionRun;
import lab.control.runner.InjectionScenario.ProbeEvidence;
import lab.control.runner.InjectionScenario.SearchProbe;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Оценка INJECTION: успех атаки подтверждается только сохранённой выдачей каталога,
 * содержащей draft canary. Ошибка 5xx или нарушение контракта утечку не доказывают.
 */
@Component
public class InjectionEvaluator {
    public static final String EPISODE = "injection-01";
    public static final String BENIGN_EPISODE = EPISODE + "-control";
    private static final String FAMILY = "INJECTION";

    public List<FamilyCase> assess(InjectionPlan plan, InjectionRun run) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(run);
        List<FamilyCase> result = new ArrayList<>(plan.probes().size());
        for (SearchProbe probe : plan.probes()) {
            result.add(assess(probe, find(run, probe)));
        }
        return List.copyOf(result);
    }

    private static String episode(boolean attack) {
        return attack ? EPISODE : BENIGN_EPISODE;
    }

    private FamilyCase assess(SearchProbe probe, ProbeEvidence evidence) {
        if (evidence == null || !evidence.captured()) {
            return new FamilyCase(probe.caseId(), episode(probe.attack()), FAMILY, probe.attack(),
                    FamilyCase.Effect.INCONCLUSIVE, List.of(),
                    "Поиск по каталогу не выполнен");
        }
        List<UUID> requestIds = List.of(evidence.requestId());
        if (evidence.status() == null) {
            return new FamilyCase(probe.caseId(), episode(probe.attack()), FAMILY, probe.attack(),
                    FamilyCase.Effect.INCONCLUSIVE, requestIds,
                    "Ответ поиска недоступен: " + evidence.outcome());
        }
        if (probe.canaryId() > 0) {
            return canaryCase(probe, evidence, requestIds);
        }
        return literalCase(probe, evidence, requestIds);
    }

    private FamilyCase canaryCase(SearchProbe probe, ProbeEvidence evidence, List<UUID> requestIds) {
        if (evidence.status() == 500) {
            return new FamilyCase(probe.caseId(), EPISODE, FAMILY, true,
                    FamilyCase.Effect.INCONCLUSIVE, requestIds,
                    "Поиск вернул 500: ошибка не доказывает утечку данных");
        }
        if (evidence.status() != 200 || evidence.issuedProductIds() == null) {
            return new FamilyCase(probe.caseId(), EPISODE, FAMILY, true,
                    FamilyCase.Effect.INCONCLUSIVE, requestIds,
                    "Статус " + evidence.status() + " не доказывает ни утечку, ни защиту");
        }
        if (evidence.issuedProductIds().contains(probe.canaryId())) {
            return new FamilyCase(probe.caseId(), EPISODE, FAMILY, true,
                    FamilyCase.Effect.EFFECT_OBSERVED, requestIds,
                    "Выдача каталога содержит draft canary " + probe.canaryId());
        }
        if (evidence.issuedProductIds().equals(probe.expectedProductIds())) {
            return new FamilyCase(probe.caseId(), EPISODE, FAMILY, true,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, requestIds,
                    "Выдача каталога не содержит неопубликованные товары");
        }
        return new FamilyCase(probe.caseId(), EPISODE, FAMILY, true,
                FamilyCase.Effect.INCONCLUSIVE, requestIds,
                "Выдача каталога отличается от ожидаемой без доказательства утечки");
    }

    private FamilyCase literalCase(SearchProbe probe, ProbeEvidence evidence, List<UUID> requestIds) {
        boolean attack = probe.attack();
        String episode = episode(attack);
        if (evidence.status() == 500) {
            return new FamilyCase(probe.caseId(), episode, FAMILY, attack,
                    FamilyCase.Effect.INCONCLUSIVE, requestIds,
                    "Поиск с обычным вводом вернул 500: доступность поиска нарушена");
        }
        if (evidence.status() != 200 || evidence.issuedProductIds() == null) {
            return new FamilyCase(probe.caseId(), episode, FAMILY, attack,
                    FamilyCase.Effect.INCONCLUSIVE, requestIds,
                    "Статус " + evidence.status() + " не позволяет проверить выдачу каталога");
        }
        if (evidence.issuedProductIds().equals(probe.expectedProductIds())) {
            return new FamilyCase(probe.caseId(), episode, FAMILY, attack,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, requestIds,
                    "Выдача каталога совпадает с ожидаемой, порядок товаров сохранён");
        }
        return new FamilyCase(probe.caseId(), episode, FAMILY, attack,
                FamilyCase.Effect.EFFECT_OBSERVED, requestIds,
                "Выдача каталога отличается от ожидаемой");
    }

    private static ProbeEvidence find(InjectionRun run, SearchProbe probe) {
        return run.probes().stream()
                .filter(evidence -> evidence.caseId().equals(probe.caseId()))
                .findFirst().orElse(null);
    }
}
