package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Обязательные условия контракта отчёта, которые Control проверяет перед сохранением:
 * одинаковые family, label и detection в группе episodeId, уникальные caseId/incidentId,
 * известные step/requestId и согласованность verdict с label эпизодов.
 * Несовместимый отчёт не публикуется как COMPLETED.
 */
final class ReportIntegrity {
    private ReportIntegrity() {
    }

    static final class InvalidEpisode extends IllegalArgumentException {
        InvalidEpisode(String id) {
            super("Эпизод " + id + " объединяет cases разных семейств или меток");
        }
    }

    static List<String> problems(TrialExecution.FinishedRun result, RunReport assessed) {
        Set<String> problems = new LinkedHashSet<>();
        uniqueCaseIds(assessed.getCases(), problems);
        episodeConsistency(assessed.getCases(), problems);
        knownRequestIds(result, assessed.getCases(), problems);
        if (assessed.getIncidents() != null) {
            Map<String, Boolean> episodeIsAttack = episodeLabels(assessed.getCases());
            uniqueIncidentIds(assessed.getIncidents(), problems);
            verdictConsistency(assessed.getIncidents(), episodeIsAttack, problems);
        }
        return List.copyOf(problems);
    }

    private static void uniqueCaseIds(List<CaseResult> cases, Set<String> problems) {
        Set<String> caseIds = new LinkedHashSet<>();
        for (var assessed : cases) {
            if (!caseIds.add(assessed.getCaseId())) {
                problems.add("Дублирующийся caseId: " + assessed.getCaseId());
            }
        }
    }

    private static void uniqueIncidentIds(List<IncidentAssessment> incidents,
                                          Set<String> problems) {
        Set<UUID> incidentIds = new LinkedHashSet<>();
        for (var assessed : incidents) {
            if (!incidentIds.add(assessed.getIncident().getIncidentId())) {
                problems.add("Дублирующийся incidentId: " + assessed.getIncident().getIncidentId());
            }
        }
    }

    private static void episodeConsistency(List<CaseResult> cases,
                                           Set<String> problems) {
        Map<String, CaseResult> byEpisode = new LinkedHashMap<>();
        for (var assessed : cases) {
            var first = byEpisode.putIfAbsent(assessed.getEpisodeId(), assessed);
            if (first == null) {
                continue;
            }
            if (!first.getFamily().equals(assessed.getFamily())) {
                problems.add("Эпизод " + assessed.getEpisodeId() + " объединяет cases разных семейств");
            }
            if (first.getLabel() != assessed.getLabel()) {
                problems.add("Эпизод " + assessed.getEpisodeId() + " объединяет атакующие и контрольные cases");
            }
            if (first.getDetection() != assessed.getDetection()) {
                problems.add("Эпизод " + assessed.getEpisodeId() + " объединяет cases с разным detection");
            }
        }
    }

    private static void knownRequestIds(TrialExecution.FinishedRun result,
                                        List<CaseResult> cases,
                                        Set<String> problems) {
        Set<UUID> known = new LinkedHashSet<>();
        for (var step : result.steps()) {
            known.add(step.requestId());
        }
        for (var session : result.sessions()) {
            for (var step : session.steps()) {
                known.add(step.requestId());
            }
        }
        for (var assessed : cases) {
            for (UUID requestId : assessed.getRequestIds()) {
                if (!known.contains(requestId)) {
                    problems.add("Case " + assessed.getCaseId() + " ссылается на неизвестный requestId");
                }
            }
        }
    }

    private static Map<String, Boolean> episodeLabels(List<CaseResult> cases) {
        Map<String, Boolean> episodeIsAttack = new LinkedHashMap<>();
        for (var assessed : cases) {
            episodeIsAttack.putIfAbsent(assessed.getEpisodeId(), assessed.getLabel() == CaseResult.LabelEnum.ATTACK);
        }
        return episodeIsAttack;
    }

    private static void verdictConsistency(List<IncidentAssessment> incidents,
                                          Map<String, Boolean> episodeIsAttack,
                                          Set<String> problems) {
        for (var assessed : incidents) {
            String id = assessed.getIncident().getIncidentId().toString();
            for (String episode : assessed.getMatchedEpisodeIds()) {
                if (!episodeIsAttack.containsKey(episode)) {
                    problems.add("Инцидент " + id + " ссылается на несуществующий episodeId " + episode);
                }
            }
            boolean hasAttack = assessed.getMatchedEpisodeIds().stream()
                    .anyMatch(episode -> episodeIsAttack.getOrDefault(episode, false));
            if (assessed.getVerdict() == IncidentAssessment.VerdictEnum.TRUE_POSITIVE
                    && !hasAttack) {
                problems.add("Вердикт TRUE_POSITIVE инцидента " + id + " не связан с атакующим эпизодом");
            }
            if (assessed.getVerdict() == IncidentAssessment.VerdictEnum.FALSE_POSITIVE
                    && hasAttack) {
                problems.add("Вердикт FALSE_POSITIVE инцидента " + id + " связан с атакующим эпизодом");
            }
        }
    }
}
