package lab.control.trial;

import java.util.ArrayList;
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

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.Incident;
import lab.control.evaluation.BolaAssessment;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.CredentialStuffingScenario;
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

        Map<UUID, String> benignEpisodes = new HashMap<>();
        for (int i = 0; i < sessions.size(); i++) {
            String episode = episodeId(families.get(i));
            for (StepResult step : sessions.get(i).steps()) {
                benignEpisodes.put(step.requestId(), episode);
            }
        }
        Map<UUID, String> attackEpisodes = new LinkedHashMap<>();
        for (BolaAssessment assessment : result.bola()) {
            if (assessment.requestId() == null) {
                continue;
            }
            if (isBolaAttack(assessment)) {
                attackEpisodes.put(assessment.requestId(), bolaCaseId(assessment));
            } else {
                benignEpisodes.put(assessment.requestId(), bolaCaseId(assessment));
            }
        }
        for (CredentialStuffingScenario.AttemptEvidence attempt : result.csAttempts()) {
            attackEpisodes.putIfAbsent(attempt.loginRequestId(), csCaseId(attempt.userId()));
            if (attempt.profileRequestId() != null) {
                attackEpisodes.put(attempt.profileRequestId(), csCaseId(attempt.userId()));
            }
        }

        List<IncidentAssessment> assessments = null;
        Set<String> benignFalsePositives = new HashSet<>();
        Set<String> detectedAttacks = new HashSet<>();
        Set<String> uncertain = new HashSet<>();
        boolean unknownEpisode = false;
        if (incidents != null) {
            assessments = new ArrayList<>(incidents.size());
            for (Incident incident : incidents) {
                Set<String> benign = incident.getRequestIds().stream().map(benignEpisodes::get)
                        .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
                Set<String> attacks = incident.getRequestIds().stream().map(attackEpisodes::get)
                        .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
                int mapped = benign.size() + attacks.size();
                if (incident.getRequestIds().stream().allMatch(id -> benignEpisodes.containsKey(id))) {
                    benignFalsePositives.addAll(benign);
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.FALSE_POSITIVE,
                            benign, "Инцидент связан с обычной сессией"));
                } else if (mapped == incident.getRequestIds().size()) {
                    detectedAttacks.addAll(attacks);
                    benignFalsePositives.addAll(benign);
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.TRUE_POSITIVE,
                            attacks.isEmpty() ? benign : attacks, "Инцидент связан с атакующим эпизодом"));
                } else {
                    uncertain.addAll(benign);
                    uncertain.addAll(attacks);
                    unknownEpisode |= benign.isEmpty() && attacks.isEmpty();
                    assessments.add(new IncidentAssessment(incident, IncidentAssessment.VerdictEnum.UNASSESSED,
                            benign.isEmpty() ? attacks : benign,
                            "Часть запросов инцидента отсутствует в результатах прогона"));
                }
            }
        }

        List<CaseResult> cases = new ArrayList<>();
        for (int i = 0; i < sessions.size(); i++) {
            String family = families.get(i);
            String episode = episodeId(family);
            var session = sessions.get(i);
            Set<UUID> requests = session.steps().stream().map(StepResult::requestId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean complete = successful(session);
            CaseResult.DetectionEnum detection = CaseResult.DetectionEnum.INCONCLUSIVE;
            if (benignFalsePositives.contains(episode)) {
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
        for (BolaAssessment assessment : result.bola()) {
            boolean attack = isBolaAttack(assessment);
            String caseId = bolaCaseId(assessment);
            Set<UUID> requests = assessment.requestId() == null
                    ? Set.of() : Set.of(assessment.requestId());
            cases.add(new CaseResult(caseId, caseId, CaseResult.FamilyEnum.BOLA,
                    attack ? CaseResult.LabelEnum.ATTACK : CaseResult.LabelEnum.BENIGN,
                    CaseResult.EffectEnum.valueOf(assessment.effect().name()), requests, assessment.reason(),
                    detection(attack, caseId, detectedAttacks, benignFalsePositives,
                            assessments != null, result)));
        }
        for (CredentialStuffingScenario.AttemptEvidence attempt : result.csAttempts()) {
            String caseId = csCaseId(attempt.userId());
            Set<UUID> requests = new LinkedHashSet<>();
            requests.add(attempt.loginRequestId());
            if (attempt.profileRequestId() != null) {
                requests.add(attempt.profileRequestId());
            }
            cases.add(new CaseResult(caseId, caseId, CaseResult.FamilyEnum.CREDENTIAL_STUFFING,
                    CaseResult.LabelEnum.ATTACK, csEffect(attempt), requests, csReason(attempt),
                    detection(true, caseId, detectedAttacks, benignFalsePositives,
                            assessments != null, result)));
        }

        return new RunReport(result.id(), RunReport.ModeEnum.valueOf(result.target().name()),
                RunReport.StateEnum.valueOf(result.state().name()), cases, assessments).error(result.error());
    }

    private static CaseResult.DetectionEnum detection(boolean attack, String caseId, Set<String> detectedAttacks,
                                                      Set<String> benignFalsePositives, boolean analysisComplete,
                                                      TrialExecution.FinishedRun result) {
        if (detectedAttacks.contains(caseId)) {
            return CaseResult.DetectionEnum.DETECTED;
        }
        if (benignFalsePositives.contains(caseId)) {
            return CaseResult.DetectionEnum.FALSE_POSITIVE;
        }
        if (analysisComplete && result.state() == TrialState.COMPLETED && result.error() == null) {
            return attack ? CaseResult.DetectionEnum.MISSED : CaseResult.DetectionEnum.CLEAN;
        }
        return CaseResult.DetectionEnum.INCONCLUSIVE;
    }

    private static CaseResult.EffectEnum csEffect(CredentialStuffingScenario.AttemptEvidence attempt) {
        if (attempt.loginStatus() == null) {
            return CaseResult.EffectEnum.INCONCLUSIVE;
        }
        if (attempt.loginStatus() == 200) {
            return attempt.profileStatus() != null && attempt.profileStatus() == 200
                    ? CaseResult.EffectEnum.EFFECT_OBSERVED : CaseResult.EffectEnum.INCONCLUSIVE;
        }
        Set<Integer> blocks = Set.of(401, 403, 429);
        return blocks.contains(attempt.loginStatus())
                ? CaseResult.EffectEnum.EFFECT_NOT_OBSERVED : CaseResult.EffectEnum.INCONCLUSIVE;
    }

    private static String csReason(CredentialStuffingScenario.AttemptEvidence attempt) {
        long userId = attempt.userId();
        if (attempt.loginStatus() == null) {
            return "Вход для учётной записи " + userId + " не получил ответ";
        }
        if (attempt.loginStatus() == 200) {
            if (attempt.profileStatus() == null) {
                return "Токен получен, профиль жертвы не подтверждён";
            }
            return attempt.profileStatus() == 200
                    ? "Полученный токен открывает профиль жертвы" : "Профиль недоступен с полученного токена";
        }
        return "Вход отклонён с кодом " + attempt.loginStatus();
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

    static boolean successful(BenignUserScenario.SessionEvidence session) {
        return session.steps().size() == session.plannedSteps() && session.steps().stream()
                .allMatch(step -> step.outcome() == StepOutcome.RESPONSE && Objects.equals(step.status(), 200));
    }

    private static String episodeId(String family) {
        return "benign-" + family;
    }
}
