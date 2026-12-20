package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Формирование DTO TrialReport и RunReport из показателей, рассчитанных RunAssessment.
 */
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
        RunAssessment.Result assessed = RunAssessment.assess(result, families);
        List<CaseResult> cases = assessed.cases().stream().map(BenignTrialReport::toCaseResult).toList();
        List<IncidentAssessment> incidents = assessed.incidents() == null ? null
                : assessed.incidents().stream().map(BenignTrialReport::toIncidentAssessment).toList();
        return new RunReport(result.id(), RunReport.ModeEnum.valueOf(result.target().name()),
                RunReport.StateEnum.valueOf(result.state().name()), cases, incidents).error(result.error());
    }

    private static CaseResult toCaseResult(RunAssessment.AssessedCase assessed) {
        return new CaseResult(assessed.caseId(), assessed.episodeId(),
                CaseResult.FamilyEnum.valueOf(assessed.family()),
                assessed.attack() ? CaseResult.LabelEnum.ATTACK : CaseResult.LabelEnum.BENIGN,
                assessed.effect(), assessed.requestIds(), assessed.reason(), assessed.detection());
    }

    private static IncidentAssessment toIncidentAssessment(RunAssessment.AssessedIncident assessed) {
        return new IncidentAssessment(assessed.incident(), assessed.verdict(),
                assessed.matchedEpisodeIds(), assessed.reason());
    }
}
