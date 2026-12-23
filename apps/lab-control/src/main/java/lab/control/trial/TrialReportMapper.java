package lab.control.trial;

import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Формирование DTO TrialReport и RunReport из показателей, рассчитанных RunAssessment.
 * Несовместимый с контрактом отчёт (ReportIntegrity) не публикуется как COMPLETED:
 * такой прогон и весь trial получают состояние INCONCLUSIVE, причины - в ошибке прогона.
 */
final class TrialReportMapper {
    private static final Logger LOG = LoggerFactory.getLogger(TrialReportMapper.class);
    private static final int ERROR_LIMIT = 500;
    private static final String ASSEMBLY_ERROR = "Не удалось сформировать отчёт прогона";

    private TrialReportMapper() {
    }

    static TrialReport trial(TrialSnapshot trial, TrialState state, List<TrialExecution.FinishedRun> results) {
        List<AssembledRun> assembled = new ArrayList<>(results.size());
        for (var result : results) {
            try {
                assembled.add(run(result, trial.families()));
            } catch (RuntimeException failure) {
                LOG.error("Не удалось собрать отчёт прогона {}", result.id(), failure);
                assembled.add(failed(result, failure instanceof ReportIntegrity.InvalidEpisode
                        ? truncate(failure.getMessage()) : ASSEMBLY_ERROR));
            }
        }
        var reportState = TrialReport.StateEnum.valueOf(state.name());
        if (reportState == TrialReport.StateEnum.COMPLETED
                && assembled.stream().anyMatch(item -> !item.problems().isEmpty())) {
            reportState = TrialReport.StateEnum.INCONCLUSIVE;
        }
        return new TrialReport(trial.id(), trial.seed(), reportState,
                assembled.stream().map(AssembledRun::report).toList(), families(trial));
    }

    static TrialReport fallback(TrialSnapshot trial, TrialState state) {
        return new TrialReport(trial.id(), trial.seed(), TrialReport.StateEnum.valueOf(state.name()),
                List.of(), families(trial));
    }

    private static LinkedHashSet<TrialReport.FamiliesEnum> families(TrialSnapshot trial) {
        return trial.families().stream().map(TrialReport.FamiliesEnum::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private record AssembledRun(RunReport report, List<String> problems) {
    }

    private static AssembledRun failed(TrialExecution.FinishedRun result, String problem) {
        var reportState = result.state() == TrialState.COMPLETED
                ? RunReport.StateEnum.INCONCLUSIVE : RunReport.StateEnum.valueOf(result.state().name());
        RunReport report = new RunReport(result.id(), RunReport.ModeEnum.valueOf(result.target().name()),
                reportState, List.of(), null, result.decisions().items(), result.decisions().complete())
                .error(result.error() == null ? problem : result.error());
        return new AssembledRun(report, List.of(problem));
    }

    private static AssembledRun run(TrialExecution.FinishedRun result, List<String> families) {
        RunReport report = ReportAssembler.run(result, RunAssessment.checks(result, families));
        List<String> problems = ReportIntegrity.problems(result, report);
        if (!problems.isEmpty()) {
            // The repository rejects invalid request or incident links even for incomplete runs.
            return failed(result, truncate("Нарушение контракта отчёта: " + String.join("; ", problems)));
        }
        return new AssembledRun(report, problems);
    }

    private static String truncate(String value) {
        return value.length() <= ERROR_LIMIT ? value : value.substring(0, ERROR_LIMIT);
    }
}
