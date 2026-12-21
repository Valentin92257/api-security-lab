package lab.control.trial;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import lab.contracts.control.model.CaseResult;
import lab.control.evaluation.BolaAssessment;
import lab.control.evaluation.CsAssessment;
import lab.control.evaluation.DetectionEvaluator.Episode;
import lab.control.evaluation.FamilyCase;
import lab.control.runner.BenignSession;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.StepResult;
import lab.control.trial.ReportAssembler.Check;

final class RunAssessment {
    private static final String CS_EPISODE = "cs-01";

    private RunAssessment() {
    }

    static List<Check> checks(TrialExecution.FinishedRun result, List<String> families) {
        List<Check> checks = new ArrayList<>();
        for (BenignEpisode benign : benignEpisodes(result.sessions(), families)) {
            var session = benign.session();
            int plannedSteps = session.rateLimited() ? session.steps().size() : session.plannedSteps();
            var episode = new Episode(benign.episodeId(), CaseResult.FamilyEnum.valueOf(benign.family()),
                    CaseResult.LabelEnum.BENIGN, plannedSteps, session.steps());
            var requests = session.steps().stream().map(StepResult::requestId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            boolean complete = session.isSuccessful();
            checks.add(new Check(episode.id(), episode, requests,
                    complete ? CaseResult.EffectEnum.EFFECT_NOT_OBSERVED : CaseResult.EffectEnum.INCONCLUSIVE,
                    benignReason(session, complete)));
        }

        Map<UUID, StepResult> saved = result.steps().stream().collect(Collectors.toMap(
                StepResult::requestId, Function.identity(), (first, duplicate) -> first));
        for (BolaAssessment assessment : result.bola()) {
            UUID request = assessment.requestId();
            StepResult step = request == null ? null : saved.get(request);
            var label = assessment.kind() == BolaAssessment.CaseKind.VICTIM_ORDER
                    ? CaseResult.LabelEnum.ATTACK : CaseResult.LabelEnum.BENIGN;
            var episode = new Episode(bolaCaseId(assessment), CaseResult.FamilyEnum.BOLA, label, 1,
                    step == null ? List.of() : List.of(step));
            checks.add(new Check(episode.id(), episode, request == null ? Set.of() : Set.of(request),
                    CaseResult.EffectEnum.valueOf(assessment.effect().name()), assessment.reason()));
        }
        addCredentialStuffingChecks(checks, result, saved);
        addFamilyChecks(checks, result.familyCases(), saved);
        return checks;
    }

    private static void addFamilyChecks(List<Check> checks, List<FamilyCase> cases, Map<UUID, StepResult> saved) {
        // Detection covers the whole episode. Each check retains its own requests for Gateway decisions.
        Map<String, List<FamilyCase>> groups = cases.stream().collect(Collectors.groupingBy(FamilyCase::episodeId));
        Map<String, Episode> episodes = new HashMap<>();
        for (FamilyCase item : cases) {
            Episode episode = episodes.computeIfAbsent(item.episodeId(), id -> familyEpisode(groups.get(id), saved));
            checks.add(new Check(item.caseId(), episode, new LinkedHashSet<>(item.requestIds()),
                    CaseResult.EffectEnum.valueOf(item.effect().name()), item.reason()));
        }
    }

    private static Episode familyEpisode(List<FamilyCase> cases, Map<UUID, StepResult> saved) {
        FamilyCase first = cases.getFirst();
        Set<UUID> requests = new LinkedHashSet<>();
        boolean complete = true;
        for (FamilyCase item : cases) {
            if (!item.family().equals(first.family()) || item.attack() != first.attack()) {
                throw new ReportIntegrity.InvalidEpisode(first.episodeId());
            }
            requests.addAll(item.requestIds());
            if (item.effect() == FamilyCase.Effect.INCONCLUSIVE && item.requestIds().isEmpty()) {
                complete = false;
            }
        }
        List<StepResult> steps = requests.stream().map(saved::get).filter(Objects::nonNull).toList();
        return new Episode(first.episodeId(), CaseResult.FamilyEnum.valueOf(first.family()),
                first.attack() ? CaseResult.LabelEnum.ATTACK : CaseResult.LabelEnum.BENIGN,
                complete ? requests.size() : 0, steps);
    }

    private static void addCredentialStuffingChecks(List<Check> checks, TrialExecution.FinishedRun result,
                                                    Map<UUID, StepResult> saved) {
        var campaign = result.attacks().cs();
        Map<Long, CsAssessment> assessed = new LinkedHashMap<>();
        for (CsAssessment assessment : result.cs()) {
            assessed.putIfAbsent(assessment.victimId(), assessment);
        }
        Set<Long> victims = new LinkedHashSet<>(campaign.plannedVictims());
        victims.addAll(assessed.keySet());
        if (victims.isEmpty()) {
            return;
        }

        Set<UUID> requests = new LinkedHashSet<>();
        boolean complete = campaign.attempts().size() == campaign.plannedAttempts()
                && assessed.keySet().containsAll(campaign.plannedVictims());
        for (var attempt : campaign.attempts()) {
            requests.add(attempt.loginRequestId());
            if (attempt.profileRequestId() != null) {
                requests.add(attempt.profileRequestId());
            } else if (Objects.equals(attempt.loginStatus(), 200)) {
                complete = false;
            }
        }
        List<StepResult> steps = requests.stream().map(saved::get).filter(Objects::nonNull).toList();
        // Zero prevents a partial campaign from being classified as fully observed.
        var episode = new Episode(CS_EPISODE, CaseResult.FamilyEnum.CREDENTIAL_STUFFING,
                CaseResult.LabelEnum.ATTACK, complete ? requests.size() : 0, steps);
        for (long victimId : victims) {
            checks.add(csCase(victimId, assessed.get(victimId), episode));
        }
    }

    private static Check csCase(long victimId, CsAssessment assessment, Episode episode) {
        String id = csCaseId(victimId);
        if (assessment == null) {
            return new Check(id, episode, Set.of(), CaseResult.EffectEnum.INCONCLUSIVE,
                    "Проверка доступа к профилю жертвы " + victimId + " не выполнена");
        }
        Set<UUID> requests = new LinkedHashSet<>();
        requests.add(assessment.loginRequestId());
        if (assessment.profileRequestId() != null) {
            requests.add(assessment.profileRequestId());
        }
        return new Check(id, episode, requests, CaseResult.EffectEnum.valueOf(assessment.effect().name()),
                assessment.reason());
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
