package lab.control.trial;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.control.evaluation.DetectionEvaluator.Episode;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;
import lab.control.trial.ReportAssembler.Check;

final class BenignTrialReport {
    private BenignTrialReport() {
    }

    static TrialReport trial(TrialSnapshot trial, TrialState state, List<TrialExecution.FinishedRun> results) {
        var families = trial.families().stream().map(TrialReport.FamiliesEnum::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<RunReport> runs = results.stream().map(result -> run(result, trial.families())).toList();
        return new TrialReport(trial.id(), trial.seed(), TrialReport.StateEnum.valueOf(state.name()), runs, families);
    }

    private static RunReport run(TrialExecution.FinishedRun result, List<String> families) {
        List<Check> checks = new ArrayList<>();
        for (int i = 0; i < result.sessions().size(); i++) {
            var session = result.sessions().get(i);
            String family = families.get(i);
            String id = "benign-" + family;
            var episode = new Episode(id, CaseResult.FamilyEnum.valueOf(family), CaseResult.LabelEnum.BENIGN,
                    session.plannedSteps(), session.steps());
            var requests = session.steps().stream().map(StepResult::requestId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean complete = successful(session);
            checks.add(new Check(id, episode, requests,
                    complete ? CaseResult.EffectEnum.EFFECT_NOT_OBSERVED : CaseResult.EffectEnum.INCONCLUSIVE,
                    complete ? "Обычная сессия завершилась" : "Обычная сессия не завершилась успешно"));
        }
        return ReportAssembler.run(result, checks);
    }

    static boolean successful(BenignUserScenario.SessionEvidence session) {
        return session.steps().size() == session.plannedSteps() && session.steps().stream()
                .allMatch(step -> step.outcome() == StepOutcome.RESPONSE && Objects.equals(step.status(), 200));
    }
}
