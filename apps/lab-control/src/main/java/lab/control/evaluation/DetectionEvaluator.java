package lab.control.evaluation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import lab.contracts.control.model.CaseResult.DetectionEnum;
import lab.contracts.control.model.CaseResult.FamilyEnum;
import lab.contracts.control.model.CaseResult.LabelEnum;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.IncidentAssessment.VerdictEnum;
import lab.contracts.detector.model.Incident;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;

public final class DetectionEvaluator {
    private DetectionEvaluator() {
    }

    /** Only actions belonging to this episode, excluding preparatory requests. */
    public record Episode(String id, FamilyEnum family, LabelEnum label, int plannedSteps, List<StepResult> steps) {
        public Episode {
            steps = List.copyOf(steps);
        }

        private boolean fullyObserved(Analysis analysis) {
            return plannedSteps > 0 && steps.size() == plannedSteps && steps.stream().allMatch(step ->
                    step.outcome() == StepOutcome.RESPONSE && analysis.observed().contains(step.requestId()));
        }
    }

    /** Created only after COMPLETED and retrieval of all final pages. */
    public record Analysis(List<Incident> incidents, Set<UUID> observed) {
        public Analysis {
            incidents = List.copyOf(incidents);
            observed = Set.copyOf(observed);
        }

        public boolean coversResponses(List<StepResult> steps) {
            return steps.stream().filter(step -> step.status() != null)
                    .allMatch(step -> observed.contains(step.requestId()));
        }
    }

    public record Result(Map<String, DetectionEnum> byEpisode, List<IncidentAssessment> incidents) {
    }

    public static Result evaluate(List<Episode> episodes, Analysis analysis) {
        Map<UUID, Episode> requests = new HashMap<>();
        Map<String, DetectionEnum> results = new HashMap<>();
        for (Episode episode : episodes) {
            if (results.put(episode.id(), DetectionEnum.INCONCLUSIVE) != null) {
                throw new IllegalArgumentException("Duplicate episode");
            }
            for (StepResult step : episode.steps()) {
                if (requests.put(step.requestId(), episode) != null) {
                    throw new IllegalArgumentException("Ambiguous request in detection plan");
                }
            }
        }
        if (analysis == null) {
            return new Result(Map.copyOf(results), null);
        }

        List<IncidentAssessment> assessments = new ArrayList<>();
        Set<String> detected = new HashSet<>();
        Set<String> uncertain = new HashSet<>();
        boolean unknownEpisode = false;
        for (Incident incident : analysis.incidents()) {
            var assessment = assess(incident, requests, analysis.observed());
            assessments.add(assessment);
            if (assessment.getVerdict() == VerdictEnum.UNASSESSED) {
                uncertain.addAll(assessment.getMatchedEpisodeIds());
                unknownEpisode |= assessment.getMatchedEpisodeIds().isEmpty();
            } else {
                detected.addAll(assessment.getMatchedEpisodeIds());
            }
        }
        for (Episode episode : episodes) {
            boolean attack = episode.label() == LabelEnum.ATTACK;
            if (detected.contains(episode.id())) {
                results.put(episode.id(), attack ? DetectionEnum.DETECTED : DetectionEnum.FALSE_POSITIVE);
            } else if (!unknownEpisode && !uncertain.contains(episode.id()) && episode.fullyObserved(analysis)) {
                results.put(episode.id(), attack ? DetectionEnum.MISSED : DetectionEnum.CLEAN);
            }
        }
        return new Result(Map.copyOf(results), List.copyOf(assessments));
    }

    private static IncidentAssessment assess(Incident incident, Map<UUID, Episode> requests, Set<UUID> observed) {
        Set<String> matched = new LinkedHashSet<>();
        Set<String> benign = new LinkedHashSet<>();
        Set<String> attackFamilies = new LinkedHashSet<>();
        boolean unknown = false;
        for (UUID id : incident.getRequestIds()) {
            Episode episode = requests.get(id);
            if (episode == null || !observed.contains(id)) {
                unknown = true;
                continue;
            }
            if (episode.label() == LabelEnum.ATTACK) {
                matched.add(episode.id());
                attackFamilies.add(episode.family().name());
            } else {
                benign.add(episode.id());
            }
        }
        matched.addAll(benign);
        if (unknown) {
            return new IncidentAssessment(incident, VerdictEnum.UNASSESSED, matched,
                    "Часть запросов инцидента не удалось сопоставить с наблюдаемыми действиями");
        }
        if (!attackFamilies.isEmpty()) {
            String reason = "Инцидент связан с проверяемой попыткой атаки";
            if (incident.getFamily() != null && !attackFamilies.equals(Set.of(incident.getFamily().name()))) {
                reason += ". Ошибка классификации: семейство определено неверно, Detector указал "
                        + incident.getFamily().name() + ", подтверждены " + String.join(", ", attackFamilies);
            }
            return new IncidentAssessment(incident, VerdictEnum.TRUE_POSITIVE, matched, reason);
        }
        return new IncidentAssessment(incident, VerdictEnum.FALSE_POSITIVE, matched,
                "Инцидент связан с обычной сессией");
    }
}
