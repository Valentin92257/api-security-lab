package lab.control.trial;

import lab.contracts.control.model.IncidentAssessment;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.StepResult;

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

    static List<String> problems(TrialExecution.FinishedRun result, RunAssessment.Result assessed) {
        Set<String> problems = new LinkedHashSet<>();
        uniqueCaseIds(assessed.cases(), problems);
        episodeConsistency(assessed.cases(), problems);
        knownRequestIds(result, assessed.cases(), problems);
        if (assessed.incidents() != null) {
            Map<String, Boolean> episodeIsAttack = episodeLabels(assessed.cases());
            uniqueIncidentIds(assessed.incidents(), problems);
            verdictConsistency(assessed.incidents(), episodeIsAttack, problems);
        }
        return List.copyOf(problems);
    }

    private static void uniqueCaseIds(List<RunAssessment.AssessedCase> cases, Set<String> problems) {
        Set<String> caseIds = new LinkedHashSet<>();
        for (var assessed : cases) {
            if (!caseIds.add(assessed.caseId())) {
                problems.add("Дублирующийся caseId: " + assessed.caseId());
            }
        }
    }

    private static void uniqueIncidentIds(List<RunAssessment.AssessedIncident> incidents,
                                          Set<String> problems) {
        Set<UUID> incidentIds = new LinkedHashSet<>();
        for (var assessed : incidents) {
            if (!incidentIds.add(assessed.incident().getIncidentId())) {
                problems.add("Дублирующийся incidentId: " + assessed.incident().getIncidentId());
            }
        }
    }

    private static void episodeConsistency(List<RunAssessment.AssessedCase> cases,
                                           Set<String> problems) {
        Map<String, RunAssessment.AssessedCase> byEpisode = new LinkedHashMap<>();
        for (var assessed : cases) {
            var first = byEpisode.putIfAbsent(assessed.episodeId(), assessed);
            if (first == null) {
                continue;
            }
            if (!first.family().equals(assessed.family())) {
                problems.add("Эпизод " + assessed.episodeId() + " объединяет cases разных семейств");
            }
            if (first.attack() != assessed.attack()) {
                problems.add("Эпизод " + assessed.episodeId() + " объединяет атакующие и контрольные cases");
            }
            if (first.detection() != assessed.detection()) {
                problems.add("Эпизод " + assessed.episodeId() + " объединяет cases с разным detection");
            }
        }
    }

    private static void knownRequestIds(TrialExecution.FinishedRun result,
                                        List<RunAssessment.AssessedCase> cases,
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
            for (UUID requestId : assessed.requestIds()) {
                if (!known.contains(requestId)) {
                    problems.add("Case " + assessed.caseId() + " ссылается на неизвестный requestId");
                }
            }        }
    }

    private static Map<String, Boolean> episodeLabels(List<RunAssessment.AssessedCase> cases) {
        Map<String, Boolean> episodeIsAttack = new LinkedHashMap<>();
        for (var assessed : cases) {
            episodeIsAttack.putIfAbsent(assessed.episodeId(), assessed.attack());
        }
        return episodeIsAttack;
    }

    private static void verdictConsistency(List<RunAssessment.AssessedIncident> incidents,
                                          Map<String, Boolean> episodeIsAttack,
                                          Set<String> problems) {
        for (var assessed : incidents) {
            String id = assessed.incident().getIncidentId().toString();
            for (String episode : assessed.matchedEpisodeIds()) {
                if (!episodeIsAttack.containsKey(episode)) {
                    problems.add("Инцидент " + id + " ссылается на несуществующий episodeId " + episode);
                }
            }
            boolean hasAttack = assessed.matchedEpisodeIds().stream()
                    .anyMatch(episode -> episodeIsAttack.getOrDefault(episode, false));
            if (assessed.verdict() == IncidentAssessment.VerdictEnum.TRUE_POSITIVE
                    && !hasAttack) {
                problems.add("Вердикт TRUE_POSITIVE инцидента " + id + " не связан с атакующим эпизодом");
            }
            if (assessed.verdict() == IncidentAssessment.VerdictEnum.FALSE_POSITIVE
                    && hasAttack) {
                problems.add("Вердикт FALSE_POSITIVE инцидента " + id + " связан с атакующим эпизодом");
            }
        }
    }
}
