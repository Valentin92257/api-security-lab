package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.detector.model.Incident;
import lab.control.evaluation.BolaAssessment;
import lab.control.evaluation.CsAssessment;
import lab.control.evaluation.FamilyCase;
import lab.control.runner.BenignSession;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Расчёт показателей отчёта по завершённому прогону: соответствие запросов и эпизодов,
 * классификация инцидентов, полнота evidence и detection по эпизодам.
 * Формирование DTO ответа выполняет TrialReportMapper.
 */
final class RunAssessment {
    private static final String CS_EPISODE = "cs-01";

    private RunAssessment() {
    }

    record AssessedCase(String caseId, String episodeId, String family, boolean attack,
                        CaseResult.EffectEnum effect, Set<UUID> requestIds, String reason,
                        CaseResult.DetectionEnum detection) {
        AssessedCase {
            requestIds = Collections.unmodifiableSet(new LinkedHashSet<>(requestIds));
        }
    }

    record AssessedIncident(Incident incident, IncidentAssessment.VerdictEnum verdict,
                            Set<String> matchedEpisodeIds, String reason) {
        AssessedIncident {
            matchedEpisodeIds = Collections.unmodifiableSet(new LinkedHashSet<>(matchedEpisodeIds));
        }
    }

    record Result(List<AssessedCase> cases, List<AssessedIncident> incidents) {
        Result {
            cases = List.copyOf(cases);
            incidents = incidents == null ? null : List.copyOf(incidents);
        }
    }

    static Result assess(TrialExecution.FinishedRun result, List<String> families) {
        List<BenignEpisode> plannedBenign = benignEpisodes(result.sessions(), families);
        EpisodeIndex index = index(result, plannedBenign);
        EpisodeDetections detections = new EpisodeDetections(
                incompleteEpisodes(result, plannedBenign, index), result.incidents() != null);

        List<AssessedIncident> incidents = null;
        if (result.incidents() != null) {
            incidents = new ArrayList<>(result.incidents().size());
            for (Incident incident : result.incidents()) {
                incidents.add(classify(incident, index, detections));
            }
        }

        List<AssessedCase> cases = new ArrayList<>();
        cases.addAll(benignCases(plannedBenign, detections));
        cases.addAll(bolaCases(result.bola(), detections));
        cases.addAll(csCases(result, detections));
        cases.addAll(familyCases(result.familyCases(), detections));
        return new Result(cases, incidents);
    }

    private record EpisodeIndex(Map<UUID, String> benignEpisodes, Map<UUID, String> attackEpisodes,
                                Map<String, String> attackFamilies) {
    }

    private record BenignEpisode(String episodeId, String family, BenignUserScenario.SessionEvidence session) {
    }

    private static EpisodeIndex index(TrialExecution.FinishedRun result, List<BenignEpisode> plannedBenign) {
        Map<UUID, String> benignEpisodes = new HashMap<>();
        for (BenignEpisode benign : plannedBenign) {
            for (StepResult step : benign.session().steps()) {
                benignEpisodes.put(step.requestId(), benign.episodeId());
            }
        }
        Map<UUID, String> attackEpisodes = new LinkedHashMap<>();
        Map<String, String> attackFamilies = new HashMap<>();
        for (BolaAssessment assessment : result.bola()) {
            if (assessment.requestId() == null) {
                continue;
            }
            if (isBolaAttack(assessment)) {
                attackEpisodes.put(assessment.requestId(), bolaCaseId(assessment));
                attackFamilies.put(bolaCaseId(assessment), "BOLA");
            } else {
                benignEpisodes.put(assessment.requestId(), bolaCaseId(assessment));
            }
        }
        for (var attempt : result.attacks().cs().attempts()) {
            attackFamilies.put(CS_EPISODE, "CREDENTIAL_STUFFING");
            attackEpisodes.putIfAbsent(attempt.loginRequestId(), CS_EPISODE);
            if (attempt.profileRequestId() != null) {
                attackEpisodes.put(attempt.profileRequestId(), CS_EPISODE);
            }
        }
        // Проверки новых семейств: атакующие шаги подтверждают detection эпизода,
        // контрольные шаги расцениваются как обычные (false positive) запросы.
        // Подготовительные login/cart-шаги не входят в requestIds проверок
        // и не подтверждают обнаружение атаки.
        for (FamilyCase assessment : result.familyCases()) {
            if (assessment.attack()) {
                attackFamilies.put(assessment.episodeId(), assessment.family());
            }
            for (UUID requestId : assessment.requestIds()) {
                if (assessment.attack()) {
                    attackEpisodes.putIfAbsent(requestId, assessment.episodeId());
                } else {
                    benignEpisodes.putIfAbsent(requestId, assessment.episodeId());
                }
            }
        }
        return new EpisodeIndex(benignEpisodes, attackEpisodes, attackFamilies);
    }

    private static AssessedIncident classify(Incident incident, EpisodeIndex index,
                                              EpisodeDetections detections) {
        Set<String> benign = episodeIds(index.benignEpisodes(), incident.getRequestIds());
        Set<String> attacks = episodeIds(index.attackEpisodes(), incident.getRequestIds());
        if (!attacks.isEmpty()) {
            detections.confirmAttack(attacks, benign);
            Set<String> matched = new LinkedHashSet<>(attacks);
            matched.addAll(benign);
            return new AssessedIncident(incident, IncidentAssessment.VerdictEnum.TRUE_POSITIVE, matched,
                    attackIncidentReason(incident, attacks, index.attackFamilies()));
        }
        if (incident.getRequestIds().stream().allMatch(index.benignEpisodes()::containsKey)) {
            detections.confirmBenign(benign);
            return new AssessedIncident(incident, IncidentAssessment.VerdictEnum.FALSE_POSITIVE, benign,
                    "Инцидент связан с обычной сессией");
        }
        detections.markUncertain(benign, attacks);
        Set<String> matched = new LinkedHashSet<>(benign);
        matched.addAll(attacks);
        return new AssessedIncident(incident, IncidentAssessment.VerdictEnum.UNASSESSED, matched,
                "Часть запросов инцидента отсутствует в результатах прогона");
    }

    private static List<AssessedCase> benignCases(List<BenignEpisode> plannedBenign,
                                                  EpisodeDetections detections) {
        List<AssessedCase> cases = new ArrayList<>(plannedBenign.size());
        for (BenignEpisode benign : plannedBenign) {
            var session = benign.session();
            Set<UUID> requests = session.steps().stream().map(StepResult::requestId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean complete = session.isSuccessful();
            cases.add(new AssessedCase(benign.episodeId(), benign.episodeId(), benign.family(), false,
                    complete ? CaseResult.EffectEnum.EFFECT_NOT_OBSERVED : CaseResult.EffectEnum.INCONCLUSIVE,
                    requests, benignReason(session, complete), detections.of(false, benign.episodeId())));
        }
        return cases;
    }

    private static List<AssessedCase> bolaCases(List<BolaAssessment> assessments,
                                                EpisodeDetections detections) {
        List<AssessedCase> cases = new ArrayList<>(assessments.size());
        for (BolaAssessment assessment : assessments) {
            boolean attack = isBolaAttack(assessment);
            String caseId = bolaCaseId(assessment);
            Set<UUID> requests = assessment.requestId() == null
                    ? Set.of() : Set.of(assessment.requestId());
            cases.add(new AssessedCase(caseId, caseId, "BOLA", attack,
                    CaseResult.EffectEnum.valueOf(assessment.effect().name()), requests, assessment.reason(),
                    detections.of(attack, caseId)));
        }
        return cases;
    }

    private static List<AssessedCase> csCases(TrialExecution.FinishedRun result,
                                              EpisodeDetections detections) {
        Map<Long, CsAssessment> assessedByVictim = new LinkedHashMap<>();
        for (CsAssessment assessment : result.cs()) {
            assessedByVictim.putIfAbsent(assessment.victimId(), assessment);
        }
        List<AssessedCase> cases = new ArrayList<>(result.attacks().cs().plannedVictims().size());
        Set<Long> plannedVictims = new LinkedHashSet<>(result.attacks().cs().plannedVictims());
        for (long victimId : plannedVictims) {
            cases.add(csCase(victimId, assessedByVictim.remove(victimId), detections));
        }
        for (CsAssessment assessment : assessedByVictim.values()) {
            cases.add(csCase(assessment.victimId(), assessment, detections));
        }
        return cases;
    }

    private static List<AssessedCase> familyCases(List<FamilyCase> assessments,
                                                 EpisodeDetections detections) {
        List<AssessedCase> cases = new ArrayList<>(assessments.size());
        for (FamilyCase assessment : assessments) {
            cases.add(new AssessedCase(assessment.caseId(), assessment.episodeId(), assessment.family(),
                    assessment.attack(), CaseResult.EffectEnum.valueOf(assessment.effect().name()),
                    new LinkedHashSet<>(assessment.requestIds()), assessment.reason(),
                    detections.of(assessment.attack(), assessment.episodeId())));
        }
        return cases;
    }

    private static AssessedCase csCase(long victimId, CsAssessment assessment, EpisodeDetections detections) {
        Set<UUID> requests = new LinkedHashSet<>();
        CaseResult.EffectEnum effect;
        String reason;
        if (assessment == null) {
            effect = CaseResult.EffectEnum.INCONCLUSIVE;
            reason = "Проверка доступа к профилю жертвы " + victimId + " не выполнена";
        } else {
            requests.add(assessment.loginRequestId());
            if (assessment.profileRequestId() != null) {
                requests.add(assessment.profileRequestId());
            }
            effect = CaseResult.EffectEnum.valueOf(assessment.effect().name());
            reason = assessment.reason();
        }
        return new AssessedCase(csCaseId(victimId), CS_EPISODE, "CREDENTIAL_STUFFING",
                true, effect, requests, reason, detections.of(true, CS_EPISODE));
    }

    /**
     * Эпизод неопределён, если хотя бы один его ожидаемый шаг не получил RESPONSE:
     * тогда нет оснований ни для MISSED, ни для CLEAN.
     */
    private static Set<String> incompleteEpisodes(TrialExecution.FinishedRun result,
                                                  List<BenignEpisode> plannedBenign,
                                                  EpisodeIndex index) {
        Set<String> incomplete = new HashSet<>();
        for (BenignEpisode benign : plannedBenign) {
            if (!benign.session().hasCompleteResponses()) {
                incomplete.add(benign.episodeId());
            }
        }
        Map<UUID, StepOutcome> outcomes = new HashMap<>();
        for (StepResult step : result.steps()) {
            outcomes.putIfAbsent(step.requestId(), step.outcome());
        }
        for (var entry : index.benignEpisodes().entrySet()) {
            if (outcomes.get(entry.getKey()) != StepOutcome.RESPONSE) {
                incomplete.add(entry.getValue());
            }
        }
        for (var entry : index.attackEpisodes().entrySet()) {
            if (outcomes.get(entry.getKey()) != StepOutcome.RESPONSE) {
                incomplete.add(entry.getValue());
            }
        }
        for (BolaAssessment assessment : result.bola()) {
            if (assessment.requestId() == null) {
                incomplete.add(bolaCaseId(assessment));
            }
        }
        for (var attempt : result.attacks().cs().attempts()) {
            if (attempt.loginStatus() != null && attempt.loginStatus() == 200
                    && attempt.profileRequestId() == null) {
                incomplete.add(CS_EPISODE);
            }
        }
        Set<Long> assessedVictims = result.cs().stream().map(CsAssessment::victimId)
                .collect(Collectors.toSet());
        if (!assessedVictims.containsAll(result.attacks().cs().plannedVictims())) {
            incomplete.add(CS_EPISODE);
        }
        if (result.attacks().cs().attempts().size() != result.attacks().cs().plannedAttempts()) {
            incomplete.add(CS_EPISODE);
        }
        for (FamilyCase assessment : result.familyCases()) {
            if (assessment.effect() == FamilyCase.Effect.INCONCLUSIVE
                    && assessment.requestIds().isEmpty()) {
                incomplete.add(assessment.episodeId());
            }
        }
        return incomplete;
    }

    private static String attackIncidentReason(Incident incident, Set<String> episodes,
                                               Map<String, String> families) {
        String reason = "Инцидент связан с атакующим эпизодом";
        Set<String> expected = episodes.stream().map(families::get)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (incident.getFamily() != null && !expected.equals(Set.of(incident.getFamily().name()))) {
            reason += ". Ошибка классификации: Detector указал " + incident.getFamily().name()
                    + ", подтверждены " + String.join(", ", expected);
        }
        return reason;
    }

    private static Set<String> episodeIds(Map<UUID, String> episodes, Set<UUID> requestIds) {
        return requestIds.stream().map(episodes::get).filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static boolean isBolaAttack(BolaAssessment assessment) {
        return assessment.kind() == BolaAssessment.CaseKind.VICTIM_ORDER;
    }

    private static String bolaCaseId(BolaAssessment assessment) {
        return switch (assessment.kind()) {
            case VICTIM_ORDER -> "bola-victim-order-" + assessment.orderId();
            case OWN_ORDER -> "bola-own-order-" + assessment.orderId();
            case MISSING_ORDER -> "bola-missing-order-" + assessment.orderId();
        };
    }

    private static String csCaseId(long userId) {
        return "cs-victim-" + userId;
    }

    private static List<BenignEpisode> benignEpisodes(List<BenignUserScenario.SessionEvidence> sessions,
                                                       List<String> families) {
        if (sessions.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> customCounts = new HashMap<>();
        List<String> resolvedFamilies = new ArrayList<>(sessions.size());
        for (var session : sessions) {
            String family = resolveFamily(session, families);
            resolvedFamilies.add(family);
            if (BenignSession.CUSTOM_PROFILE.equals(session.profile())) {
                customCounts.merge(family, 1, Integer::sum);
            }
        }
        List<BenignEpisode> episodes = new ArrayList<>(sessions.size());
        for (int i = 0; i < sessions.size(); i++) {
            var session = sessions.get(i);
            String family = resolvedFamilies.get(i);
            String episodeId = BenignSession.CUSTOM_PROFILE.equals(session.profile())
                    && customCounts.getOrDefault(family, 0) == 1
                    ? "benign-" + family
                    : "benign-" + session.profile() + "-" + (i + 1);
            episodes.add(new BenignEpisode(episodeId, family, session));
        }
        return episodes;
    }

    private static String resolveFamily(BenignUserScenario.SessionEvidence session, List<String> families) {
        if (session.family() != null && families.contains(session.family())) {
            return session.family();
        }
        return families.getFirst();
    }

    private static String benignReason(BenignUserScenario.SessionEvidence session, boolean complete) {
        if (!complete) {
            return "Обычная сессия не завершилась успешно";
        }
        return session.rateLimited()
                ? "Обычная сессия завершилась (вход ограничен защитой с кодом 429)"
                : "Обычная сессия завершилась";
    }
}
