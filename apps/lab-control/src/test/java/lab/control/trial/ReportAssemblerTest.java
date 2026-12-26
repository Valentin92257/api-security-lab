package lab.control.trial;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.CaseResult.DetectionEnum;
import lab.contracts.control.model.CaseResult.EffectEnum;
import lab.contracts.control.model.CaseResult.GatewayDecisionEnum;
import lab.contracts.control.model.CaseResult.LabelEnum;
import lab.contracts.control.model.IncidentAssessment.VerdictEnum;
import lab.contracts.detector.model.Incident;
import lab.contracts.runtime.model.GatewayDecision;
import lab.control.evaluation.DetectionEvaluator;
import lab.control.evaluation.DetectionEvaluator.Analysis;
import lab.control.evaluation.DetectionEvaluator.Episode;
import lab.control.fixture.ShopTarget;
import lab.control.runner.BenignSession;
import lab.control.runner.BenignUserScenario.SessionEvidence;
import lab.control.runner.GatewayTarget;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class ReportAssemblerTest {
    private final UUID trial = UUID.randomUUID();
    private final UUID run = UUID.randomUUID();
    private final UUID request = UUID.randomUUID();
    private final StepResult step = step(request, 401);
    private static final AttackScenarios.AttackRun NO_ATTACKS = AttackScenarios.planned(
            new AttackScenarios.Plan(null, null, List.of(), null, null, null, 0));

    @ParameterizedTest
    @CsvSource(nullValues = "UNAVAILABLE", value = {
            "ATTACK, EFFECT_OBSERVED,     200, FORWARDED, INCIDENT, DETECTED",
            "ATTACK, EFFECT_OBSERVED,     200, FORWARDED, EMPTY,    MISSED",
            "ATTACK, EFFECT_NOT_OBSERVED, 401, BLOCKED,   INCIDENT, DETECTED",
            "ATTACK, EFFECT_NOT_OBSERVED, 401, FORWARDED, INCIDENT, DETECTED",
            "BENIGN, EFFECT_NOT_OBSERVED, 200, FORWARDED, INCIDENT, FALSE_POSITIVE",
            "ATTACK, EFFECT_OBSERVED,     200, FORWARDED, MISSING,  INCONCLUSIVE",
            "ATTACK, EFFECT_OBSERVED,     200, UNAVAILABLE, INCIDENT, DETECTED",
            "ATTACK, INCONCLUSIVE,        502, UNKNOWN,   INCIDENT, DETECTED",
            "ATTACK, INCONCLUSIVE,        404, FORWARDED, INCIDENT, DETECTED"
    })
    void preservesIndependentFindings(LabelEnum label, EffectEnum effect, int status, GatewayDecisionEnum route,
                                     String detector, DetectionEnum expected) {
        var episode = new Episode("ep", CaseResult.FamilyEnum.BOLA, label, 1, List.of(step(request, status)));
        var check = new ReportAssembler.Check("case", episode, Set.of(request), effect, "Evaluation evidence");
        var analysis = switch (detector) {
            case "INCIDENT" -> new Analysis(List.of(incident(request)), Set.of(request));
            case "EMPTY" -> new Analysis(List.of(), Set.of(request));
            default -> null;
        };
        var decision = switch (route) {
            case FORWARDED -> new GatewayDecision(request, GatewayDecision.DecisionEnum.FORWARDED).shopStatus(status);
            case BLOCKED -> new GatewayDecision(request, GatewayDecision.DecisionEnum.BLOCKED)
                    .policyId("gateway.jwt").kind(GatewayDecision.KindEnum.SECURITY).reason("TOKEN_EXPIRED");
            case UNKNOWN -> new GatewayDecision(request, GatewayDecision.DecisionEnum.UNKNOWN);
            case null -> null;
        };
        var snapshot = decision == null ? GatewayDecisionMapper.Snapshot.unavailable("unavailable")
                : new GatewayDecisionMapper.Snapshot(Map.of(request, decision), null);
        var state = !snapshot.complete() || analysis == null ? TrialState.INCONCLUSIVE : TrialState.COMPLETED;
        var result = new TrialExecution.FinishedRun(run, ShopTarget.PROTECTED, state, List.of(),
                snapshot, analysis, snapshot.error(), 1, true, List.of(), List.of(), episode.steps(), NO_ATTACKS, List.of());
        var report = ReportAssembler.run(result, List.of(check));
        assertThat(report.getCases().getFirst().getEffect()).isEqualTo(effect);
        assertThat(report.getCases().getFirst().getGatewayDecision())
                .isEqualTo(route == null ? GatewayDecisionEnum.UNKNOWN : route);
        assertThat(report.getCases().getFirst().getDetection()).isEqualTo(expected);
        assertThat(report.getGatewayDecisions()).isEqualTo(snapshot.items());
        assertThat(report.getGatewayDecisionsComplete()).isEqualTo(decision != null);
        if (analysis == null) {
            assertThat(report.getIncidents()).isNull();
        } else {
            assertThat(report.getIncidents()).extracting(assessment -> assessment.getIncident())
                    .containsExactlyElementsOf(analysis.incidents());
        }
    }

    @Test
    void aCompleteNonSuccessfulHttpResponseCanStillBeClean() {
        var session = new SessionEvidence(BenignSession.CUSTOM_PROFILE, "BOLA",
                "192.0.2.1", "private-login", 1, List.of(step), false, false);
        var trialSnapshot = new TrialSnapshot(trial, List.of("BOLA"), 42, null, "RUNNING",
                OffsetDateTime.now(), 1, 1, false, null, null, null);
        var result = new TrialExecution.FinishedRun(run, ShopTarget.PROTECTED, TrialState.INCONCLUSIVE,
                List.of(session), GatewayDecisionMapper.Snapshot.unavailable("unavailable"),
                new Analysis(List.of(), Set.of(request)), null, 1, true, List.of(), List.of(),
                session.steps(), NO_ATTACKS, List.of());
        var report = TrialReportMapper.trial(trialSnapshot, TrialState.INCONCLUSIVE, List.of(result));
        var check = report.getRuns().getFirst().getCases().getFirst();
        assertThat(check.getEffect()).isEqualTo(EffectEnum.INCONCLUSIVE);
        assertThat(check.getDetection()).isEqualTo(DetectionEnum.CLEAN);
        assertThat(report.toString()).doesNotContain("private-login", "192.0.2.1");
    }

    @Test
    void oneConfirmedIncidentCoversMultipleChecksDespiteIncompleteEvidence() {
        UUID second = UUID.randomUUID();
        var episode = new Episode("ep", CaseResult.FamilyEnum.BOLA, LabelEnum.ATTACK, 3,
                List.of(step, step(second, 200)));
        var incident = incident(request).family(Incident.FamilyEnum.REPLAY);
        var analysis = new Analysis(List.of(incident), Set.of(request));
        assertThat(analysis.coversResponses(episode.steps())).isFalse();
        var result = new TrialExecution.FinishedRun(run, ShopTarget.PROTECTED, TrialState.INCONCLUSIVE, List.of(),
                GatewayDecisionMapper.Snapshot.unavailable("missing"), analysis, null, 2, true,
                List.of(), List.of(), episode.steps(), NO_ATTACKS, List.of());
        var report = ReportAssembler.run(result, List.of(
                new ReportAssembler.Check("one", episode, Set.of(request), EffectEnum.INCONCLUSIVE, "Unknown"),
                new ReportAssembler.Check("two", episode, Set.of(second), EffectEnum.EFFECT_OBSERVED, "Confirmed")));
        assertThat(report.getCases()).extracting(CaseResult::getDetection)
                .containsExactly(DetectionEnum.DETECTED, DetectionEnum.DETECTED);
        assertThat(report.getIncidents()).singleElement().satisfies(assessment -> {
            assertThat(assessment.getVerdict()).isEqualTo(VerdictEnum.TRUE_POSITIVE);
            assertThat(assessment.getReason()).contains("неверно");
        });
    }

    @Test
    void reportsClassificationMismatchWhenDetectorNamesOnlyOneOfTwoMatchedAttackFamilies() {
        UUID second = UUID.randomUUID();
        var episodes = List.of(
                new Episode("bola", CaseResult.FamilyEnum.BOLA, LabelEnum.ATTACK, 1, List.of(step)),
                new Episode("cs", CaseResult.FamilyEnum.CREDENTIAL_STUFFING, LabelEnum.ATTACK, 1,
                        List.of(step(second, 200))));
        var incident = incident(request).family(Incident.FamilyEnum.BOLA).requestIds(Set.of(request, second));
        var result = DetectionEvaluator.evaluate(episodes, new Analysis(List.of(incident), Set.of(request, second)));

        assertThat(result.byEpisode()).containsEntry("bola", DetectionEnum.DETECTED)
                .containsEntry("cs", DetectionEnum.DETECTED);
        assertThat(result.incidents()).singleElement().satisfies(assessment -> {
            assertThat(assessment.getVerdict()).isEqualTo(VerdictEnum.TRUE_POSITIVE);
            assertThat(assessment.getReason()).contains("Ошибка классификации", "BOLA", "CREDENTIAL_STUFFING");
        });
    }

    @Test
    void partlyMatchedIncidentStaysUnassessedEvenWhenAnotherIncidentConfirmsDetection() {
        var episode = new Episode("ep", CaseResult.FamilyEnum.BOLA, LabelEnum.ATTACK, 1, List.of(step));
        var partial = incident(request).requestIds(Set.of(request, UUID.randomUUID()));
        var result = DetectionEvaluator.evaluate(List.of(episode), new Analysis(List.of(partial), Set.of(request)));
        assertThat(result.byEpisode().get("ep")).isEqualTo(DetectionEnum.INCONCLUSIVE);
        assertThat(result.incidents().getFirst().getVerdict()).isEqualTo(VerdictEnum.UNASSESSED);
        assertThat(result.incidents().getFirst().getMatchedEpisodeIds()).containsExactly("ep");
        var confirmed = new Analysis(List.of(partial, incident(request)), Set.of(request));
        var detected = DetectionEvaluator.evaluate(List.of(episode), confirmed);
        assertThat(detected.byEpisode().get("ep")).isEqualTo(DetectionEnum.DETECTED);
        assertThat(detected.incidents().getFirst().getVerdict()).isEqualTo(VerdictEnum.UNASSESSED);
    }

    @Test
    void missingLogsOrUnknownEvidenceCannotProduceCleanOrMissed() {
        for (LabelEnum label : LabelEnum.values()) {
            var episode = new Episode("ep", CaseResult.FamilyEnum.BOLA, label, 1, List.of(step));
            var missing = DetectionEvaluator.evaluate(List.of(episode), new Analysis(List.of(), Set.of()));
            assertThat(missing.byEpisode().get("ep")).isEqualTo(DetectionEnum.INCONCLUSIVE);
            var unknown = DetectionEvaluator.evaluate(List.of(episode),
                    new Analysis(List.of(incident(UUID.randomUUID())), Set.of(request)));
            assertThat(unknown.byEpisode().get("ep")).isEqualTo(DetectionEnum.INCONCLUSIVE);
            assertThat(unknown.incidents().getFirst().getVerdict()).isEqualTo(VerdictEnum.UNASSESSED);
        }
    }

    private Incident incident(UUID id) {
        return new Incident(UUID.randomUUID(), OffsetDateTime.now(), Set.of(id), "Suspicious activity");
    }

    private StepResult step(UUID id, int status) {
        return new StepResult(trial, run, id, GatewayTarget.PROTECTED, "GET", "/api/v1/products", status,
                StepOutcome.RESPONSE, OffsetDateTime.now(), 1, null);
    }
}
