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
 * Несовместимый с контрактом отчёт (ReportIntegrity) не публикуется как COMPLETED:
 * такой прогон и весь trial получают состояние INCONCLUSIVE, причины - в ошибке прогона.
 */
final class TrialReportMapper {
    private static final int ERROR_LIMIT = 500;

    private TrialReportMapper() {
    }

    static TrialReport trial(TrialSnapshot trial, TrialState state, List<TrialExecution.FinishedRun> results) {
        var families = trial.families().stream().map(TrialReport.FamiliesEnum::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<AssembledRun> assembled = results.stream()
                .map(result -> run(result, trial.families())).toList();
        var reportState = TrialReport.StateEnum.valueOf(state.name());
        if (reportState == TrialReport.StateEnum.COMPLETED
                && assembled.stream().anyMatch(item -> !item.problems().isEmpty())) {
            reportState = TrialReport.StateEnum.INCONCLUSIVE;
        }
        return new TrialReport(trial.id(), trial.seed(), reportState,
                assembled.stream().map(AssembledRun::report).toList(), families);
    }

    private record AssembledRun(RunReport report, List<String> problems) {
    }

    private static AssembledRun run(TrialExecution.FinishedRun result, List<String> families) {
        RunAssessment.Result assessed = RunAssessment.assess(result, families);
        List<String> problems = ReportIntegrity.problems(result, assessed);
        List<CaseResult> cases = assessed.cases().stream().map(TrialReportMapper::toCaseResult).toList();
        List<IncidentAssessment> incidents = assessed.incidents() == null ? null
                : assessed.incidents().stream().map(TrialReportMapper::toIncidentAssessment).toList();
        RunReport report = new RunReport(result.id(), RunReport.ModeEnum.valueOf(result.target().name()),
                RunReport.StateEnum.valueOf(result.state().name()), cases, incidents).error(result.error());
        if (!problems.isEmpty()) {
            if (report.getState() == RunReport.StateEnum.COMPLETED) {
                report.setState(RunReport.StateEnum.INCONCLUSIVE);
            }
            report.setError(truncate("Нарушение контракта отчёта: " + String.join("; ", problems)));
        }
        return new AssembledRun(report, problems);
    }

    private static String truncate(String value) {
        return value.length() <= ERROR_LIMIT ? value : value.substring(0, ERROR_LIMIT);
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
