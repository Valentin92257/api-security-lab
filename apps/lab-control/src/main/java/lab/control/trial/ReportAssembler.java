package lab.control.trial;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.RunReport;
import lab.control.evaluation.DetectionEvaluator;
import lab.control.evaluation.DetectionEvaluator.Episode;

final class ReportAssembler {
    private ReportAssembler() {
    }

    record Check(String id, Episode episode, Set<UUID> requests, CaseResult.EffectEnum effect, String reason) {
    }

    static RunReport run(TrialExecution.FinishedRun result, List<Check> checks) {
        var episodes = checks.stream().map(Check::episode).distinct().toList();
        var detection = DetectionEvaluator.evaluate(episodes, result.analysis());
        var gateway = result.decisions();
        var cases = checks.stream().map(check -> {
            var episode = check.episode();
            return new CaseResult(check.id(), episode.id(), episode.family(), episode.label(), check.effect(),
                    check.requests(), check.reason(), detection.byEpisode().get(episode.id()))
                    .gatewayDecision(gateway.decisionFor(check.requests()));
        }).toList();
        return new RunReport(result.id(), RunReport.ModeEnum.valueOf(result.target().name()),
                RunReport.StateEnum.valueOf(result.state().name()), cases, detection.incidents(),
                gateway.items(), gateway.complete()).error(result.error());
    }
}
