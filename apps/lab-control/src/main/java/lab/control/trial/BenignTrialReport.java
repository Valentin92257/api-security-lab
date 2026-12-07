package lab.control.trial;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.Incident;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;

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
        var sessions = result.sessions();
        var incidents = result.incidents();
        Map<UUID, String> episodes = new HashMap<>();
        for (int i = 0; i < sessions.size(); i++) {
            String episode = episodeId(families.get(i));
            for (StepResult step : sessions.get(i).steps()) {
                episodes.put(step.requestId(), episode);
            }
        }

        List<IncidentAssessment> assessments = null;
        Set<String> falsePositives = new HashSet<>();
        Set<String> uncertain = new HashSet<>();
        boolean unknownEpisode = false;
        if (incidents != null) {
            assessments = new ArrayList<>(incidents.size());
            for (Incident incident : incidents) {
                Set<String> matched = incident.getRequestIds().stream().map(episodes::get).filter(Objects::nonNull)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                if (incident.getRequestIds().stream().allMatch(episodes::containsKey)) {
                    falsePositives.addAll(matched);
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.FALSE_POSITIVE,
                            matched, "Инцидент связан с обычной сессией"));
                } else {
                    uncertain.addAll(matched);
                    unknownEpisode |= matched.isEmpty();
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.UNASSESSED,
                            matched, "Часть запросов инцидента отсутствует в результатах обычных сессий"));
                }
            }
        }

        List<CaseResult> cases = new ArrayList<>(sessions.size());
        for (int i = 0; i < sessions.size(); i++) {
            String family = families.get(i);
            String episode = episodeId(family);
            var session = sessions.get(i);
            Set<UUID> requests = session.steps().stream().map(StepResult::requestId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean complete = successful(session);
            CaseResult.DetectionEnum detection = CaseResult.DetectionEnum.INCONCLUSIVE;
            if (falsePositives.contains(episode)) {
                detection = CaseResult.DetectionEnum.FALSE_POSITIVE;
            } else if (assessments != null && complete && !unknownEpisode && !uncertain.contains(episode)) {
                detection = CaseResult.DetectionEnum.CLEAN;
            }
            cases.add(new CaseResult(episode, episode, CaseResult.FamilyEnum.valueOf(family),
                    CaseResult.LabelEnum.BENIGN,
                    complete ? CaseResult.EffectEnum.EFFECT_NOT_OBSERVED : CaseResult.EffectEnum.INCONCLUSIVE,
                    requests, complete ? "Обычная сессия завершилась" : "Обычная сессия не завершилась успешно",
                    detection));
        }

        return new RunReport(result.id(), RunReport.ModeEnum.valueOf(result.target().name()),
                RunReport.StateEnum.valueOf(result.state().name()), cases, assessments).error(result.error());
    }

    static boolean successful(BenignUserScenario.SessionEvidence session) {
        return session.steps().size() == session.plannedSteps() && session.steps().stream()
                .allMatch(step -> step.outcome() == StepOutcome.RESPONSE && Objects.equals(step.status(), 200));
    }

    private static String episodeId(String family) {
        return "benign-" + family;
    }
}
