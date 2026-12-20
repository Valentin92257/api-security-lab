package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.Incident;
import lab.control.evaluation.BolaAssessment;
import lab.control.evaluation.CsAssessment;
import lab.control.evaluation.FamilyCase;
import lab.control.runner.BenignSession;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;

import java.util.*;
import java.util.stream.Collectors;

final class BenignTrialReport {
    private static final String CS_EPISODE = "cs-01";

    private BenignTrialReport() {
    }

    static TrialReport trial(TrialSnapshot trial, TrialState state, List<TrialExecution.FinishedRun> results) {
        var families = trial.families().stream().map(TrialReport.FamiliesEnum::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<RunReport> runs = results.stream().map(result -> run(result, trial.families())).toList();
        if (state == TrialState.COMPLETED
                && runs.stream().anyMatch(run -> run.getState() == RunReport.StateEnum.INCONCLUSIVE)) {
            state = TrialState.INCONCLUSIVE;
        }
        return new TrialReport(trial.id(), trial.seed(), TrialReport.StateEnum.valueOf(state.name()), runs, families);
    }

    private static RunReport run(TrialExecution.FinishedRun result, List<String> families) {
        var plannedBenign = benignEpisodes(result.sessions(), families);
        var incidents = result.incidents();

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

        Set<String> incompleteEpisodes = incompleteEpisodes(result, plannedBenign, benignEpisodes, attackEpisodes);
        List<IncidentAssessment> assessments = null;
        Set<String> benignProvenEpisodes = new HashSet<>();
        Set<String> detectedAttackEpisodes = new HashSet<>();
        Set<String> uncertainEpisodes = new HashSet<>();
        boolean unknownEpisode = false;
        if (incidents != null) {
            assessments = new ArrayList<>(incidents.size());
            for (Incident incident : incidents) {
                Set<String> benign = episodeIds(benignEpisodes, incident.getRequestIds());
                Set<String> attacks = episodeIds(attackEpisodes, incident.getRequestIds());
                if (!attacks.isEmpty()) {
                    detectedAttackEpisodes.addAll(attacks);
                    benignProvenEpisodes.addAll(benign);
                    Set<String> matched = new LinkedHashSet<>(attacks);
                    matched.addAll(benign);
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.TRUE_POSITIVE,
                            matched, attackIncidentReason(incident, attacks, attackFamilies)));
                } else if (incident.getRequestIds().stream().allMatch(benignEpisodes::containsKey)) {
                    benignProvenEpisodes.addAll(benign);
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.FALSE_POSITIVE,
                            benign, "Инцидент связан с обычной сессией"));
                } else {
                    uncertainEpisodes.addAll(benign);
                    uncertainEpisodes.addAll(attacks);
                    unknownEpisode |= benign.isEmpty() && attacks.isEmpty();
                    Set<String> matched = new LinkedHashSet<>(benign);
                    matched.addAll(attacks);
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.UNASSESSED,
                            matched, "Часть запросов инцидента отсутствует в результатах прогона"));
                }
            }
        }

        boolean analysisComplete = assessments != null;
        List<CaseResult> cases = new ArrayList<>();
        for (BenignEpisode benign : plannedBenign) {
            var session = benign.session();
            Set<UUID> requests = session.steps().stream().map(StepResult::requestId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean complete = session.isSuccessful();
            cases.add(new CaseResult(benign.episodeId(), benign.episodeId(),
                    CaseResult.FamilyEnum.valueOf(benign.family()),
                    CaseResult.LabelEnum.BENIGN,
                    complete ? CaseResult.EffectEnum.EFFECT_NOT_OBSERVED : CaseResult.EffectEnum.INCONCLUSIVE,
                    requests, benignReason(session, complete),
                    detection(false, benign.episodeId(), detectedAttackEpisodes, benignProvenEpisodes,
                            uncertainEpisodes, unknownEpisode, incompleteEpisodes, analysisComplete)));
        }
        for (BolaAssessment assessment : result.bola()) {
            boolean attack = isBolaAttack(assessment);
            String caseId = bolaCaseId(assessment);
            Set<UUID> requests = assessment.requestId() == null
                    ? Set.of() : Set.of(assessment.requestId());
            cases.add(new CaseResult(caseId, caseId, CaseResult.FamilyEnum.BOLA,
                    attack ? CaseResult.LabelEnum.ATTACK : CaseResult.LabelEnum.BENIGN,
                    CaseResult.EffectEnum.valueOf(assessment.effect().name()), requests, assessment.reason(),
                    detection(attack, caseId, detectedAttackEpisodes, benignProvenEpisodes,
                            uncertainEpisodes, unknownEpisode, incompleteEpisodes, analysisComplete)));
        }
        Map<Long, CsAssessment> assessedByVictim = new LinkedHashMap<>();
        for (CsAssessment assessment : result.cs()) {
            assessedByVictim.putIfAbsent(assessment.victimId(), assessment);
        }
        Set<Long> plannedVictims = new LinkedHashSet<>(result.attacks().cs().plannedVictims());
        for (long victimId : plannedVictims) {
            CsAssessment assessment = assessedByVictim.remove(victimId);
            cases.add(csCase(victimId, assessment, detectedAttackEpisodes, benignProvenEpisodes,
                    uncertainEpisodes, unknownEpisode, incompleteEpisodes, analysisComplete));
        }
        for (CsAssessment assessment : assessedByVictim.values()) {
            cases.add(csCase(assessment.victimId(), assessment, detectedAttackEpisodes, benignProvenEpisodes,
                    uncertainEpisodes, unknownEpisode, incompleteEpisodes, analysisComplete));
        }
        for (FamilyCase assessment : result.familyCases()) {
            cases.add(new CaseResult(assessment.caseId(), assessment.episodeId(),
                    CaseResult.FamilyEnum.valueOf(assessment.family()),
                    assessment.attack() ? CaseResult.LabelEnum.ATTACK : CaseResult.LabelEnum.BENIGN,
                    CaseResult.EffectEnum.valueOf(assessment.effect().name()),
                    new LinkedHashSet<>(assessment.requestIds()), assessment.reason(),
                    detection(assessment.attack(), assessment.episodeId(), detectedAttackEpisodes,
                            benignProvenEpisodes, uncertainEpisodes, unknownEpisode, incompleteEpisodes,
                            analysisComplete)));
        }

        var report = new RunReport(result.id(), RunReport.ModeEnum.valueOf(result.target().name()),
                RunReport.StateEnum.valueOf(result.state().name()), cases, assessments).error(result.error());
        if (result.state() == TrialState.COMPLETED) {
            String conflict = inconsistentEpisode(cases);
            if (conflict != null) {
                return report.state(RunReport.StateEnum.INCONCLUSIVE)
                        .error("Эпизод " + conflict + " содержит несовместимые результаты");
            }
        }
        return report;
    }

    private static String inconsistentEpisode(List<CaseResult> cases) {
        Map<String, CaseResult> episodes = new HashMap<>();
        for (CaseResult current : cases) {
            CaseResult first = episodes.putIfAbsent(current.getEpisodeId(), current);
            if (first != null && (first.getFamily() != current.getFamily()
                    || first.getLabel() != current.getLabel() || first.getDetection() != current.getDetection())) {
                return current.getEpisodeId();
            }
        }
        return null;
    }

    private static CaseResult csCase(long victimId, CsAssessment assessment,
                                     Set<String> detectedAttackEpisodes, Set<String> benignProvenEpisodes,
                                     Set<String> uncertainEpisodes, boolean unknownEpisode,
                                     Set<String> incompleteEpisodes, boolean analysisComplete) {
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
        return new CaseResult(csCaseId(victimId), CS_EPISODE, CaseResult.FamilyEnum.CREDENTIAL_STUFFING,
                CaseResult.LabelEnum.ATTACK, effect, requests, reason,
                detection(true, CS_EPISODE, detectedAttackEpisodes, benignProvenEpisodes,
                        uncertainEpisodes, unknownEpisode, incompleteEpisodes, analysisComplete));
    }

    /**
     * Эпизод неопределён, если хотя бы один его ожидаемый шаг не получил RESPONSE:
     * тогда нет оснований ни для MISSED, ни для CLEAN.
     */
    private static Set<String> incompleteEpisodes(TrialExecution.FinishedRun result,
                                                  List<BenignEpisode> plannedBenign,
                                                  Map<UUID, String> benignEpisodes,
                                                  Map<UUID, String> attackEpisodes) {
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
        for (var entry : benignEpisodes.entrySet()) {
            if (outcomes.get(entry.getKey()) != StepOutcome.RESPONSE) {
                incomplete.add(entry.getValue());
            }
        }
        for (var entry : attackEpisodes.entrySet()) {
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

    private static CaseResult.DetectionEnum detection(boolean attack, String episode,
                                                      Set<String> detectedAttackEpisodes,
                                                      Set<String> benignProvenEpisodes,
                                                      Set<String> uncertainEpisodes,
                                                      boolean unknownEpisode,
                                                      Set<String> incompleteEpisodes,
                                                      boolean analysisComplete) {
        if (attack && detectedAttackEpisodes.contains(episode)) {
            return CaseResult.DetectionEnum.DETECTED;
        }
        if (!attack && benignProvenEpisodes.contains(episode)) {
            return CaseResult.DetectionEnum.FALSE_POSITIVE;
        }
        if (!analysisComplete || unknownEpisode || uncertainEpisodes.contains(episode)
                || incompleteEpisodes.contains(episode)) {
            return CaseResult.DetectionEnum.INCONCLUSIVE;
        }
        return attack ? CaseResult.DetectionEnum.MISSED : CaseResult.DetectionEnum.CLEAN;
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

    private record BenignEpisode(String episodeId, String family, BenignUserScenario.SessionEvidence session) {
    }
}
