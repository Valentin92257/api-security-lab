package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.Incident;
import lab.contracts.runtime.model.GatewayDecision;
import lab.control.evaluation.BolaAssessment;
import lab.control.evaluation.CsAssessment;
import lab.control.evaluation.DetectionEvaluator.Analysis;
import lab.control.evaluation.FamilyCase;
import lab.control.fixture.ShopTarget;
import lab.control.runner.*;
import lab.control.runner.CredentialStuffingScenario.AttemptEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TrialReportMapperTest {
    private static final GatewayDecisionMapper.Snapshot NO_DECISIONS =
            GatewayDecisionMapper.Snapshot.unavailable("Unavailable");
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-14T12:00:00Z");

    private final UUID trialId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private final TrialSnapshot trial = new TrialSnapshot(trialId, List.of("BOLA"), 42, 42,
            "RUNNING", NOW, 0, 0, false, null, null, null);

    @Test
    void linksAllCredentialStuffingAttemptsToTheSingleAttackEpisodeAndKeepsThreeAccessCases() {
        UUID okLogin1 = UUID.randomUUID();
        UUID okProfile1 = UUID.randomUUID();
        UUID okLogin2 = UUID.randomUUID();
        UUID okProfile2 = UUID.randomUUID();
        UUID okLogin3 = UUID.randomUUID();
        UUID okProfile3 = UUID.randomUUID();
        UUID badLogin1 = UUID.randomUUID();
        UUID badLogin2 = UUID.randomUUID();

        List<StepResult> steps = List.of(
                step(okLogin1, "POST", "/api/v1/auth/login", 200),
                step(okProfile1, "GET", "/api/v1/users/101", 200),
                step(badLogin1, "POST", "/api/v1/auth/login", 401),
                step(okLogin2, "POST", "/api/v1/auth/login", 200),
                step(okProfile2, "GET", "/api/v1/users/102", 200),
                step(badLogin2, "POST", "/api/v1/auth/login", 401),
                step(okLogin3, "POST", "/api/v1/auth/login", 200),
                step(okProfile3, "GET", "/api/v1/users/103", 200));
        List<AttemptEvidence> attempts = List.of(
                new AttemptEvidence(101, okLogin1, 200, okProfile1, 200, 101L),
                new AttemptEvidence(102, okLogin2, 200, okProfile2, 200, 102L),
                new AttemptEvidence(103, okLogin3, 200, okProfile3, 200, 103L),
                new AttemptEvidence(101, badLogin1, 401, null, null, null),
                new AttemptEvidence(103, badLogin2, 401, null, null, null));
        List<CsAssessment> assessments = List.of(
                observed(101, okLogin1, okProfile1),
                observed(102, okLogin2, okProfile2),
                observed(103, okLogin3, okProfile3));
        Incident merged = incident(okLogin1, okProfile1, badLogin1, okLogin2, okProfile2,
                badLogin2, okLogin3, okProfile3);

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(),
                attempts, assessments, steps, List.of(merged));

        List<CaseResult> cases = report.getCases();
        assertThat(cases).hasSize(3);
        assertThat(cases).allSatisfy(caseResult -> {
            assertThat(caseResult.getFamily()).isEqualTo(CaseResult.FamilyEnum.CREDENTIAL_STUFFING);
            assertThat(caseResult.getLabel()).isEqualTo(CaseResult.LabelEnum.ATTACK);
            assertThat(caseResult.getEpisodeId()).isEqualTo("cs-01");
            assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.DETECTED);
        });
        assertThat(cases).extracting(CaseResult::getCaseId)
                .containsExactlyInAnyOrder("cs-victim-101", "cs-victim-102", "cs-victim-103");
        assertThat(cases).extracting(CaseResult::getRequestIds)
                .containsExactlyInAnyOrder(Set.of(okLogin1, okProfile1), Set.of(okLogin2, okProfile2),
                        Set.of(okLogin3, okProfile3));

        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.TRUE_POSITIVE);
            assertThat(incident.getMatchedEpisodeIds()).containsExactly("cs-01");
        });
    }

    @Test
    void reportsMultipleProfiledBenignSessionsWithNon200StatusesAndRateLimit() {
        UUID fp1 = UUID.randomUUID();
        UUID fp2 = UUID.randomUUID();
        UUID reg = UUID.randomUUID();
        UUID typoCoupon = UUID.randomUUID();
        UUID checkout = UUID.randomUUID();
        UUID natFail = UUID.randomUUID();

        List<StepResult> forgotSteps = List.of(
                step(fp1, "POST", "/api/v1/auth/login", 401),
                step(fp2, "POST", "/api/v1/auth/login", 429));
        List<StepResult> couponSteps = List.of(
                step(reg, "POST", "/api/v1/auth/register", 201),
                step(typoCoupon, "PUT", "/api/v1/cart/coupon", 404),
                step(checkout, "POST", "/api/v1/orders", 201));
        List<StepResult> natSteps = List.of(step(natFail, "POST", "/api/v1/auth/login", 401));

        List<BenignUserScenario.SessionEvidence> sessions = List.of(
                new BenignUserScenario.SessionEvidence(
                        BenignProfile.FORGOT_PASSWORD.id(), "CREDENTIAL_STUFFING", "198.51.100.10", "cs_benign_01", 4,
                        forgotSteps, true, true),
                new BenignUserScenario.SessionEvidence(
                        BenignProfile.COUPON_TRIAL_AND_CHECKOUT.id(), "CREDENTIAL_STUFFING", "198.51.100.11", "bg_42_1", 3,
                        couponSteps, true, false),
                new BenignUserScenario.SessionEvidence(
                        BenignProfile.SHARED_OFFICE_NAT.id(), "CREDENTIAL_STUFFING", "198.51.100.12", "bg_42_2", 1,
                        natSteps, true, false));
        List<StepResult> allSteps = new ArrayList<>();
        allSteps.addAll(forgotSteps);
        allSteps.addAll(couponSteps);
        allSteps.addAll(natSteps);

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), sessions, List.of(),
                List.of(), List.of(), allSteps, List.of(incident(natFail)));

        assertThat(report.getCases()).hasSize(3);
        assertThat(report.getCases()).extracting(CaseResult::getEpisodeId).containsExactly(
                "benign-forgot-password-1", "benign-coupon-trial-checkout-2", "benign-shared-office-nat-3");
        assertThat(report.getCases()).allSatisfy(c -> {
            assertThat(c.getFamily()).isEqualTo(CaseResult.FamilyEnum.CREDENTIAL_STUFFING);
            assertThat(c.getLabel()).isEqualTo(CaseResult.LabelEnum.BENIGN);
            assertThat(c.getEffect()).isEqualTo(CaseResult.EffectEnum.EFFECT_NOT_OBSERVED);
        });
        assertThat(report.getCases().get(0).getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN);
        assertThat(report.getCases().get(0).getReason()).contains("429");
        assertThat(report.getCases().get(1).getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN);
        assertThat(report.getCases().get(2).getDetection()).isEqualTo(CaseResult.DetectionEnum.FALSE_POSITIVE);
        assertThat(report.getIncidents()).singleElement().satisfies(inc -> {
            assertThat(inc.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.FALSE_POSITIVE);
            assertThat(inc.getMatchedEpisodeIds()).containsExactly("benign-shared-office-nat-3");
        });
    }

    @Test
    void preservesPlannedFamilyIndependentOfSessionOrder() {
        StepResult csStep = step(UUID.randomUUID(), "POST", "/api/v1/auth/login", 200);
        StepResult bolaStep = step(UUID.randomUUID(), "GET", "/api/v1/orders/6", 200);
        StepResult shopperStep = step(UUID.randomUUID(), "GET", "/api/v1/products", 200);
        var csSession = new BenignUserScenario.SessionEvidence(
                BenignProfile.FORGOT_PASSWORD.id(), "CREDENTIAL_STUFFING", "198.51.100.10", "cs_benign_01", 1,
                List.of(csStep), true, false);
        var bolaSession = new BenignUserScenario.SessionEvidence(
                BenignProfile.RETURNING_CUSTOMER.id(), "BOLA", "198.51.100.11", "bola_benign_01", 1,
                List.of(bolaStep), true, false);
        var shopperSession = new BenignUserScenario.SessionEvidence(
                BenignProfile.FULL_SHOPPER.id(), "BOLA", "198.51.100.12", "bg_42_1", 1,
                List.of(shopperStep), true, false);

        RunReport firstOrder = report(List.of("BOLA", "CREDENTIAL_STUFFING"),
                List.of(csSession, shopperSession), List.of(),
                List.of(), List.of(), List.of(csStep, shopperStep), List.of());
        RunReport shiftedOrder = report(List.of("BOLA", "CREDENTIAL_STUFFING"),
                List.of(csSession, bolaSession, shopperSession), List.of(),
                List.of(), List.of(), List.of(csStep, bolaStep, shopperStep), List.of());

        assertThat(firstOrder.getCases()).extracting(CaseResult::getFamily).containsExactly(
                CaseResult.FamilyEnum.CREDENTIAL_STUFFING, CaseResult.FamilyEnum.BOLA);
        assertThat(shiftedOrder.getCases()).extracting(CaseResult::getFamily).containsExactly(
                CaseResult.FamilyEnum.CREDENTIAL_STUFFING, CaseResult.FamilyEnum.BOLA, CaseResult.FamilyEnum.BOLA);
        assertThat(shiftedOrder.getCases()).allSatisfy(c ->
                assertThat(c.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN));
    }

    @Test
    void marksUnexpectedErrorOnFinalStepAsCleanWhenAllPlannedResponsesReceivedAndInconclusiveWhenStepsSkipped() {
        StepResult loginOk = step(UUID.randomUUID(), "POST", "/api/v1/auth/login", 200);
        StepResult checkout409 = step(UUID.randomUUID(), "POST", "/api/v1/orders", 409);
        StepResult skippedLogin = step(UUID.randomUUID(), "POST", "/api/v1/auth/login", 200);
        StepResult skipped409 = step(UUID.randomUUID(), "POST", "/api/v1/orders", 409);

        var fullWithFinal409 = new BenignUserScenario.SessionEvidence(
                BenignProfile.FULL_SHOPPER.id(), "BOLA", "198.51.100.10", "bg_42_1", 2,
                List.of(loginOk, checkout409), false, false);
        var abortedWithSkippedStep = new BenignUserScenario.SessionEvidence(
                BenignProfile.FULL_SHOPPER.id(), "BOLA", "198.51.100.11", "bg_42_2", 3,
                List.of(skippedLogin, skipped409), false, false);

        RunReport report = report(List.of("BOLA"),
                List.of(fullWithFinal409, abortedWithSkippedStep), List.of(),
                List.of(), List.of(), List.of(loginOk, checkout409, skippedLogin, skipped409), List.of());

        assertThat(report.getCases()).hasSize(2);
        assertThat(report.getCases().get(0)).satisfies(c -> {
            assertThat(c.getEffect()).isEqualTo(CaseResult.EffectEnum.INCONCLUSIVE);
            assertThat(c.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN);
        });
        assertThat(report.getCases().get(1)).satisfies(c -> {
            assertThat(c.getEffect()).isEqualTo(CaseResult.EffectEnum.INCONCLUSIVE);
            assertThat(c.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE);
        });
    }

    @Test
    void resolvesAnIncidentOfSeveralRequestsBelongingToOneEpisode() {
        UUID login = UUID.randomUUID();
        UUID cart = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(login, "POST", "/api/v1/auth/login", 200),
                step(cart, "GET", "/api/v1/cart", 200));
        List<BenignUserScenario.SessionEvidence> sessions = List.of(session(steps));

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), sessions, List.of(),
                List.of(), List.of(), steps, List.of(incident(login, cart)));

        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.FALSE_POSITIVE));
        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.FALSE_POSITIVE);
            assertThat(incident.getMatchedEpisodeIds()).containsExactly("benign-CREDENTIAL_STUFFING");
        });
    }

    @Test
    void leavesPartlyMatchedAttackIncidentUnassessed() {
        UUID okLogin = UUID.randomUUID();
        UUID okProfile = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(okLogin, "POST", "/api/v1/auth/login", 200),
                step(okProfile, "GET", "/api/v1/users/101", 200));
        List<AttemptEvidence> attempts = List.of(new AttemptEvidence(101, okLogin, 200, okProfile, 200, 101L));
        List<CsAssessment> assessments = List.of(observed(101, okLogin, okProfile));

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(),
                attempts, assessments, steps, List.of(incident(okLogin, UUID.randomUUID())));

        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE));
        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.UNASSESSED);
            assertThat(incident.getMatchedEpisodeIds()).containsExactly("cs-01");
        });
    }

    @Test
    void leavesPartlyMatchedBenignIncidentUnassessed() {
        StepResult saved = step(UUID.randomUUID(), "GET", "/api/v1/cart", 200);
        List<StepResult> steps = List.of(saved);
        RunReport report = report(List.of("BOLA"), List.of(session(steps)), List.of(),
                List.of(), List.of(), steps, List.of(incident(saved.requestId(), UUID.randomUUID())));

        assertThat(report.getIncidents()).singleElement().satisfies(incident ->
                assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.UNASSESSED));
        assertThat(report.getCases()).singleElement().satisfies(result ->
                assertThat(result.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE));
    }

    @Test
    void assessesFinishedEpisodesAfterCancellationWhenDetectorFinished() {
        StepResult completed = step(UUID.randomUUID(), "GET", "/api/v1/cart", 200);
        StepResult interrupted = step(UUID.randomUUID(), "GET", "/api/v1/cart", null, StepOutcome.INTERRUPTED);
        var sessions = List.of(session(List.of(completed), true), session(List.of(interrupted), false));
        RunReport report = report(List.of("BOLA", "REPLAY"), sessions, List.of(), List.of(),
                List.of(), List.of(), List.of(completed, interrupted), List.of(), TrialState.CANCELLED, null);

        assertThat(report.getCases()).extracting(CaseResult::getDetection)
                .containsExactly(CaseResult.DetectionEnum.CLEAN, CaseResult.DetectionEnum.INCONCLUSIVE);
    }

    @Test
    void marksEveryUnprovenCaseInconclusiveWhenAnIncidentMatchesNoKnownRequest() {
        UUID okLogin = UUID.randomUUID();
        UUID okProfile = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(okLogin, "POST", "/api/v1/auth/login", 200),
                step(okProfile, "GET", "/api/v1/users/101", 200));
        List<AttemptEvidence> attempts = List.of(new AttemptEvidence(101, okLogin, 200, okProfile, 200, 101L));
        List<CsAssessment> assessments = List.of(observed(101, okLogin, okProfile));

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(),
                attempts, assessments, steps, List.of(incident(UUID.randomUUID())));

        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE));
        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.UNASSESSED);
            assertThat(incident.getMatchedEpisodeIds()).isEmpty();
        });
    }

    @Test
    void reportsMissedAttackEpisodeWhenRunHasNoIncidents() {
        UUID okLogin = UUID.randomUUID();
        UUID okProfile = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(okLogin, "POST", "/api/v1/auth/login", 200),
                step(okProfile, "GET", "/api/v1/users/101", 200));
        List<AttemptEvidence> attempts = List.of(new AttemptEvidence(101, okLogin, 200, okProfile, 200, 101L));
        List<CsAssessment> assessments = List.of(observed(101, okLogin, okProfile));

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(),
                attempts, assessments, steps, List.of());

        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.MISSED));
    }

    @Test
    void distinguishesBolaEffectForDisclosedForeignOrderAndStrict404() {
        UUID disclosed = UUID.randomUUID();
        UUID blocked = UUID.randomUUID();
        UUID own = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(disclosed, "GET", "/api/v1/orders/11", 200),
                step(blocked, "GET", "/api/v1/orders/12", 404),
                step(own, "GET", "/api/v1/orders/13", 200),
                step(missing, "GET", "/api/v1/orders/14", 404));
        List<BolaAssessment> bola = List.of(
                new BolaAssessment(BolaAssessment.CaseKind.VICTIM_ORDER, 11,
                        BolaAssessment.Effect.EFFECT_OBSERVED, disclosed, "Foreign order disclosed", null),
                new BolaAssessment(BolaAssessment.CaseKind.VICTIM_ORDER, 12,
                        BolaAssessment.Effect.EFFECT_NOT_OBSERVED, blocked, "Owner check returned a strict 404", null),
                new BolaAssessment(BolaAssessment.CaseKind.OWN_ORDER, 13,
                        BolaAssessment.Effect.EFFECT_NOT_OBSERVED, own, "Own order blocked", null),
                new BolaAssessment(BolaAssessment.CaseKind.MISSING_ORDER, 14,
                        BolaAssessment.Effect.EFFECT_NOT_OBSERVED, missing, "Missing order 404", null));

        RunReport report = report(List.of("BOLA"), List.of(), bola,
                List.of(), List.of(), steps, List.of());

        assertThat(report.getCases()).filteredOn(caseResult -> caseResult.getCaseId().equals("bola-victim-order-11"))
                .singleElement().satisfies(caseResult -> {
                    assertThat(caseResult.getLabel()).isEqualTo(CaseResult.LabelEnum.ATTACK);
                    assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.EFFECT_OBSERVED);
                    assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.MISSED);
                });
        assertThat(report.getCases()).filteredOn(caseResult -> caseResult.getCaseId().equals("bola-victim-order-12"))
                .singleElement().satisfies(caseResult -> {
                    assertThat(caseResult.getLabel()).isEqualTo(CaseResult.LabelEnum.ATTACK);
                    assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.EFFECT_NOT_OBSERVED);
                });
        assertThat(report.getCases())
                .filteredOn(caseResult -> caseResult.getLabel() == CaseResult.LabelEnum.BENIGN)
                .allSatisfy(caseResult ->
                        assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN));
    }

    @Test
    void doesNotReportMissedWhenAnAttackStepDidNotReceiveAResponse() {
        UUID okLogin = UUID.randomUUID();
        UUID okProfile = UUID.randomUUID();
        UUID brokenLogin = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(okLogin, "POST", "/api/v1/auth/login", 200),
                step(okProfile, "GET", "/api/v1/users/101", 200),
                step(brokenLogin, "POST", "/api/v1/auth/login", null, StepOutcome.TIMEOUT));
        List<AttemptEvidence> attempts = List.of(
                new AttemptEvidence(101, okLogin, 200, okProfile, 200, 101L),
                new AttemptEvidence(102, brokenLogin, null, null, null, null));
        List<CsAssessment> assessments = List.of(observed(101, okLogin, okProfile));

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(),
                attempts, assessments, steps, List.of());

        assertThat(report.getCases()).singleElement().satisfies(caseResult -> {
            assertThat(caseResult.getEpisodeId()).isEqualTo("cs-01");
            assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE);
        });
    }

    @Test
    void keepsPlannedAccessCasesWhenTheCampaignIsCancelledAfterDetectionStarted() {
        UUID badLogin1 = UUID.randomUUID();
        UUID badLogin2 = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(badLogin1, "POST", "/api/v1/auth/login", 401),
                step(badLogin2, "POST", "/api/v1/auth/login", 401));
        List<AttemptEvidence> attempts = List.of(
                new AttemptEvidence(101, badLogin1, 401, null, null, null),
                new AttemptEvidence(102, badLogin2, 401, null, null, null));
        Incident detected = incident(badLogin1, badLogin2);

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(), attempts,
                List.of(101L, 102L, 103L), List.of(), steps, List.of(detected), TrialState.CANCELLED, null);

        assertThat(report.getCases()).hasSize(3)
                .extracting(CaseResult::getCaseId)
                .containsExactlyInAnyOrder("cs-victim-101", "cs-victim-102", "cs-victim-103");
        assertThat(report.getCases()).allSatisfy(caseResult -> {
            assertThat(caseResult.getEpisodeId()).isEqualTo("cs-01");
            assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.INCONCLUSIVE);
            assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.DETECTED);
        });
        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.TRUE_POSITIVE);
            assertThat(incident.getMatchedEpisodeIds()).containsExactly("cs-01");
        });
        assertThat(report.getCases()).extracting(CaseResult::getEpisodeId)
                .containsAll(report.getIncidents().getFirst().getMatchedEpisodeIds());
    }

    @Test
    void keepsPlannedAccessCasesInconclusiveWhenTheCampaignBreaksBeforeTheFirstValidPair() {
        UUID badLogin = UUID.randomUUID();
        List<StepResult> steps = List.of(step(badLogin, "POST", "/api/v1/auth/login", 401));
        List<AttemptEvidence> attempts = List.of(new AttemptEvidence(101, badLogin, 401, null, null, null));

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(), attempts,
                List.of(101L, 102L, 103L), List.of(), steps, List.of(), TrialState.INCONCLUSIVE,
                "Выполнение прогона прервано");

        assertThat(report.getCases()).hasSize(3);
        assertThat(report.getCases()).allSatisfy(caseResult -> {
            assertThat(caseResult.getEpisodeId()).isEqualTo("cs-01");
            assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.INCONCLUSIVE);
            assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE);
        });
    }

    @Test
    void includesResultsOfBothCompletedModes() {
        var vulnerable = run(ShopTarget.VULNERABLE, TrialState.COMPLETED, 1, false);
        var protectedRun = run(ShopTarget.PROTECTED, TrialState.COMPLETED, 1, false);

        TrialReport report = TrialReportMapper.trial(trial, TrialState.COMPLETED,
                List.of(vulnerable, protectedRun));

        assertThat(report.getState()).isEqualTo(TrialReport.StateEnum.COMPLETED);
        assertThat(report.getRuns()).extracting(RunReport::getMode)
                .containsExactly(RunReport.ModeEnum.VULNERABLE, RunReport.ModeEnum.PROTECTED);
        assertThat(report.getRuns()).allSatisfy(result -> {
            assertThat(result.getIncidents()).isEmpty();
            assertThat(result.getCases()).singleElement().satisfies(caseResult -> {
                assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.EFFECT_NOT_OBSERVED);
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN);
            });
        });
    }

    @Test
    void keepsUnfinishedAnalysisDistinctFromAnEmptyIncidentList() {
        var unfinished = run(ShopTarget.VULNERABLE, TrialState.INCONCLUSIVE, 1, true);

        TrialReport report = TrialReportMapper.trial(trial, TrialState.INCONCLUSIVE, List.of(unfinished));

        assertThat(report.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(report.getRuns()).singleElement().satisfies(result -> {
            assertThat(result.getState()).isEqualTo(RunReport.StateEnum.INCONCLUSIVE);
            assertThat(result.getError()).isEqualTo("Detector не завершил анализ");
            assertThat(result.getIncidents()).isNull();
            assertThat(result.getCases()).singleElement().satisfies(caseResult ->
                    assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE));
        });
    }

    @Test
    void preservesPartialResultsWithoutAddingAnUnstartedMode() {
        var cancelled = run(ShopTarget.VULNERABLE, TrialState.CANCELLED, 3, false);

        TrialReport report = TrialReportMapper.trial(trial, TrialState.CANCELLED, List.of(cancelled));

        assertThat(report.getState()).isEqualTo(TrialReport.StateEnum.CANCELLED);
        assertThat(report.getRuns()).singleElement().satisfies(result -> {
            assertThat(result.getMode()).isEqualTo(RunReport.ModeEnum.VULNERABLE);
            assertThat(result.getState()).isEqualTo(RunReport.StateEnum.CANCELLED);
            assertThat(result.getCases()).singleElement().satisfies(caseResult -> {
                assertThat(caseResult.getRequestIds()).hasSize(1);
                assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.INCONCLUSIVE);
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE);
            });
        });
    }

    @ParameterizedTest
    @CsvSource({"VULNERABLE,200", "PROTECTED,200", "VULNERABLE,3", "PROTECTED,3"})
    void doesNotMarkCampaignAsMissedWhenAttemptCountDiffersFromPlan(ShopTarget target, int plannedAttempts) {
        List<StepResult> steps = new ArrayList<>();
        List<AttemptEvidence> attempts = new ArrayList<>();
        List<CsAssessment> assessed = new ArrayList<>();
        List<Long> victims = List.of(101L, 102L, 103L);
        for (long victim : victims) {
            UUID login = UUID.randomUUID();
            UUID profile = UUID.randomUUID();
            steps.add(new StepResult(trialId, runId, login, GatewayTarget.valueOf(target.name()), "POST",
                    "/api/v1/auth/login", 200, StepOutcome.RESPONSE, NOW, 1, null));
            steps.add(new StepResult(trialId, runId, profile, GatewayTarget.valueOf(target.name()), "GET",
                    "/api/v1/users/" + victim, 200, StepOutcome.RESPONSE, NOW, 1, null));
            attempts.add(new AttemptEvidence(victim, login, 200, profile, 200, victim));
            assessed.add(observed(victim, login, profile));
        }
        if (plannedAttempts == victims.size()) {
            attempts.add(new AttemptEvidence(104L, UUID.randomUUID(), null, null, null, null));
        }
        var finished = new TrialExecution.FinishedRun(runId, target, TrialState.CANCELLED,
                List.of(), NO_DECISIONS, analysis(List.of(), steps),
                null, steps.size(), true, List.of(), assessed, steps,
                attackRun(new AttackScenarios.CredentialStuffingRun(attempts, attempts.subList(0, victims.size()),
                        victims, plannedAttempts)),
                List.of());

        RunReport report = trialReport(List.of("CREDENTIAL_STUFFING"), finished).getRuns().getFirst();

        assertThat(report.getCases()).hasSize(3).allSatisfy(result -> {
            assertThat(result.getEffect()).isEqualTo(CaseResult.EffectEnum.EFFECT_OBSERVED);
            assertThat(result.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE);
        });
    }

    @ParameterizedTest
    @EnumSource(value = Incident.FamilyEnum.class, names = {"BOLA", "CREDENTIAL_STUFFING"})
    void explainsWrongClassificationWithoutChangingConfirmedDetection(Incident.FamilyEnum family) {
        UUID login = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        var attempt = new AttemptEvidence(101L, login, 200, profile, 200, 101L);
        var incident = incident(login).family(family);

        var report = report(List.of("CREDENTIAL_STUFFING"), List.of(), List.of(), List.of(attempt),
                List.of(observed(101L, login, profile)),
                List.of(step(login, "POST", "/api/v1/auth/login", 200),
                        step(profile, "GET", "/api/v1/users/101", 200)), List.of(incident));

        assertThat(report.getCases()).singleElement().satisfies(result ->
                assertThat(result.getDetection()).isEqualTo(CaseResult.DetectionEnum.DETECTED));
        assertThat(report.getIncidents()).singleElement().satisfies(result -> {
            assertThat(result.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.TRUE_POSITIVE);
            if (family == Incident.FamilyEnum.BOLA) {
                assertThat(result.getReason()).contains("Ошибка классификации", "BOLA", "CREDENTIAL_STUFFING");
            } else {
                assertThat(result.getReason()).doesNotContain("Ошибка классификации");
            }
        });
    }

    @ParameterizedTest
    @CsvSource({
            "replay-01,         TRUE_POSITIVE,  DETECTED, CLEAN",
            "replay-01-control, FALSE_POSITIVE, MISSED,   FALSE_POSITIVE"
    })
    void mapsIncidentToItsEpisode(String episode, IncidentAssessment.VerdictEnum verdict,
                                  CaseResult.DetectionEnum attackDetection, CaseResult.DetectionEnum controlDetection) {
        UUID attack = UUID.randomUUID();
        UUID control = UUID.randomUUID();
        UUID matched = episode.equals("replay-01") ? attack : control;
        RunReport report = pairedReport(attack, control, "replay-01-control", List.of(incident(matched)))
                .getRuns().getFirst();

        assertThat(report.getIncidents()).singleElement().satisfies(item -> {
            assertThat(item.getVerdict()).isEqualTo(verdict);
            assertThat(item.getMatchedEpisodeIds()).containsExactly(episode);
        });
        assertThat(report.getCases()).allMatch(c -> c.getFamily() == CaseResult.FamilyEnum.REPLAY)
                .extracting(CaseResult::getLabel, CaseResult::getEpisodeId, CaseResult::getDetection,
                        CaseResult::getEffect, CaseResult::getRequestIds)
                .containsExactlyInAnyOrder(
                        tuple(CaseResult.LabelEnum.ATTACK, "replay-01", attackDetection,
                                CaseResult.EffectEnum.EFFECT_OBSERVED, Set.of(attack)),
                        tuple(CaseResult.LabelEnum.BENIGN, "replay-01-control", controlDetection,
                                CaseResult.EffectEnum.EFFECT_NOT_OBSERVED, Set.of(control)));
    }

    @Test
    void sharesDetectionAcrossFamilyCasesButKeepsEachGatewayDecision() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<StepResult> steps = List.of(step(first, "GET", "/api/v1/products", 200),
                step(second, "GET", "/api/v1/products", 403));
        var decisions = new GatewayDecisionMapper.Snapshot(Map.of(
                first, new GatewayDecision(first, GatewayDecision.DecisionEnum.FORWARDED).shopStatus(200),
                second, new GatewayDecision(second, GatewayDecision.DecisionEnum.BLOCKED)
                        .policyId("gateway.test").kind(GatewayDecision.KindEnum.SECURITY).reason("DENIED")), null);
        var cases = List.of(
                new FamilyCase("first", "injection-01", "INJECTION", true,
                        FamilyCase.Effect.EFFECT_OBSERVED, List.of(first), "Observed"),
                new FamilyCase("second", "injection-01", "INJECTION", true,
                        FamilyCase.Effect.EFFECT_NOT_OBSERVED, List.of(second), "Blocked"));
        var finished = new TrialExecution.FinishedRun(runId, ShopTarget.VULNERABLE, TrialState.COMPLETED,
                List.of(), decisions, analysis(List.of(incident(second)), steps), null, steps.size(), true,
                List.of(), List.of(), steps, AttackScenarios.planned(
                        new AttackScenarios.Plan(null, null, List.of(), null, null, null, 0)), cases);

        RunReport run = trialReport(List.of("INJECTION"), finished).getRuns().getFirst();

        assertThat(run.getState()).isEqualTo(RunReport.StateEnum.COMPLETED);
        assertThat(run.getGatewayDecisionsComplete()).isTrue();
        assertThat(run.getGatewayDecisions()).containsExactlyElementsOf(decisions.items());
        assertThat(run.getCases()).extracting(CaseResult::getCaseId, CaseResult::getDetection,
                        CaseResult::getGatewayDecision)
                .containsExactly(
                        tuple("first", CaseResult.DetectionEnum.DETECTED, CaseResult.GatewayDecisionEnum.FORWARDED),
                        tuple("second", CaseResult.DetectionEnum.DETECTED, CaseResult.GatewayDecisionEnum.BLOCKED));
    }

    @Test
    void unexecutedFamilyChecksStayInTheReportAsInconclusive() {
        List<FamilyCase> familyCases = List.of(
                new FamilyCase("ij-canary-leak", "injection-01", "INJECTION",
                        true, FamilyCase.Effect.INCONCLUSIVE,
                        List.of(), "Проверка не выполнена"));

        RunReport report = familyReport(List.of("INJECTION"), List.of(), List.of(), familyCases)
                .getRuns().getFirst();

        assertThat(report.getCases()).singleElement().satisfies(caseResult -> {
            assertThat(caseResult.getLabel()).isEqualTo(CaseResult.LabelEnum.ATTACK);
            assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.INCONCLUSIVE);
            assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE);
            assertThat(caseResult.getRequestIds()).isEmpty();
        });
    }

    @Test
    void keepsEvaluationOrderOfCaseRequestsAndMatchedEpisodes() {
        UUID login = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        UUID benignStepId = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(login, "POST", "/api/v1/auth/login", 200),
                step(profile, "GET", "/api/v1/users/101", 200),
                step(benignStepId, "GET", "/api/v1/cart", 200));
        List<AttemptEvidence> attempts = List.of(new AttemptEvidence(101, login, 200, profile, 200, 101L));
        List<CsAssessment> assessments = List.of(observed(101, login, profile));

        RunReport report = report(List.of("CREDENTIAL_STUFFING"), List.of(session(List.of(steps.getLast()))),
                List.of(), attempts, assessments, steps, List.of(incident(benignStepId, login)));

        assertThat(report.getCases()).filteredOn(caseResult -> caseResult.getCaseId().equals("cs-victim-101"))
                .singleElement().satisfies(caseResult ->
                        assertThat(caseResult.getRequestIds()).containsExactly(login, profile));
        assertThat(report.getIncidents().getFirst().getMatchedEpisodeIds())
                .containsExactly("cs-01", "benign-CREDENTIAL_STUFFING");
    }

    @Test
    void duplicateIncidentIdDoesNotPublishTheReportAsCompleted() {
        UUID requestId = UUID.randomUUID();
        UUID incidentId = UUID.randomUUID();
        List<StepResult> steps = List.of(step(requestId, "GET", "/api/v1/cart", 200));
        List<Incident> incidents = List.of(
                new Incident(incidentId, NOW, new LinkedHashSet<>(List.of(requestId)), "synthetic"),
                new Incident(incidentId, NOW, new LinkedHashSet<>(List.of(requestId)), "synthetic"));

        var finished = finishedRun(List.of(session(steps)), steps, incidents, List.of());
        TrialReport trial = trialReport(List.of("BOLA"), finished);

        assertThat(trial.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getState()).isEqualTo(RunReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getError()).contains("incidentId");
    }

    @Test
    void mixedLabelsInOneEpisodeDoNotPublishTheReportAsCompleted() {
        UUID attackRequest = UUID.randomUUID();
        UUID controlRequest = UUID.randomUUID();
        TrialReport trial = pairedReport(attackRequest, controlRequest, "replay-01", List.of());

        assertThat(trial.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getState()).isEqualTo(RunReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getError()).contains("Эпизод replay-01");
    }

    private TrialReport pairedReport(UUID attackRequest, UUID controlRequest, String controlEpisode,
                                     List<Incident> incidents) {
        List<StepResult> steps = List.of(
                step(attackRequest, "POST", "/api/v1/orders", 201),
                step(controlRequest, "POST", "/api/v1/orders", 201));
        List<FamilyCase> familyCases = List.of(
                new FamilyCase("rp-same-request", "replay-01", "REPLAY",
                        true, FamilyCase.Effect.EFFECT_OBSERVED,
                        List.of(attackRequest), "Повтор создал второй заказ"),
                new FamilyCase("rp-benign-retry", controlEpisode, "REPLAY",
                        false, FamilyCase.Effect.EFFECT_NOT_OBSERVED,
                        List.of(controlRequest), "Повтор вернул прежний заказ"));
        return familyReport(List.of("REPLAY"), steps, incidents, familyCases);
    }

    @Test
    void caseWithUnknownRequestIdDoesNotPublishTheReportAsCompleted() {
        UUID known = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        List<StepResult> steps = List.of(step(known, "GET", "/api/v1/products", 200));
        List<FamilyCase> familyCases = List.of(
                new FamilyCase("ij-canary-leak", "injection-01", "INJECTION",
                        true, FamilyCase.Effect.EFFECT_OBSERVED,
                        List.of(known), "Утечка"),
                new FamilyCase("ij-literal-percent", "injection-01-control",
                        "INJECTION", false, FamilyCase.Effect.EFFECT_NOT_OBSERVED,
                        List.of(unknown), "Контроль"));

        TrialReport trial = familyReport(List.of("INJECTION"), steps, List.of(), familyCases);

        assertThat(trial.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getError()).contains("неизвестный requestId");
    }

    @Test
    void reportIntegrityRejectsVerdictsThatContradictEpisodeLabels() {
        var benignCase = new CaseResult("rp-benign", "ep-ben", CaseResult.FamilyEnum.REPLAY, CaseResult.LabelEnum.BENIGN,
                CaseResult.EffectEnum.EFFECT_NOT_OBSERVED, Set.of(), "r", CaseResult.GatewayDecisionEnum.UNKNOWN,
                CaseResult.DetectionEnum.CLEAN);
        var attackCase = new CaseResult("rp-attack", "ep-attack", CaseResult.FamilyEnum.REPLAY, CaseResult.LabelEnum.ATTACK,
                CaseResult.EffectEnum.EFFECT_OBSERVED, Set.of(), "r", CaseResult.GatewayDecisionEnum.UNKNOWN,
                CaseResult.DetectionEnum.DETECTED);
        var truePositiveWithoutAttack = new IncidentAssessment(incident(),
                IncidentAssessment.VerdictEnum.TRUE_POSITIVE, Set.of("ep-ben"), "r");
        var falsePositiveWithAttack = new IncidentAssessment(incident(),
                IncidentAssessment.VerdictEnum.FALSE_POSITIVE, Set.of("ep-attack"), "r");
        var matchedUnknownEpisode = new IncidentAssessment(incident(),
                IncidentAssessment.VerdictEnum.TRUE_POSITIVE, Set.of("ep-attack", "ep-ghost"), "r");

        var finished = finishedRun(List.of(), List.of(), List.of(), List.of());
        var assessed = new RunReport(runId, RunReport.ModeEnum.VULNERABLE, RunReport.StateEnum.COMPLETED,
                List.of(benignCase, attackCase),
                List.of(truePositiveWithoutAttack, falsePositiveWithAttack, matchedUnknownEpisode), List.of(), true);

        assertThat(ReportIntegrity.problems(finished, assessed)).hasSize(3);
    }

    @Test
    void inconclusiveRunKeepsItsOwnErrorWhenIntegrityProblemsExist() {
        UUID requestId = UUID.randomUUID();
        UUID incidentId = UUID.randomUUID();
        List<StepResult> steps = List.of(step(requestId, "GET", "/api/v1/cart", 200));
        List<Incident> incidents = List.of(
                new Incident(incidentId, NOW, new LinkedHashSet<>(List.of(requestId)), "synthetic"),
                new Incident(incidentId, NOW, new LinkedHashSet<>(List.of(requestId)), "synthetic"));
        var finished = new TrialExecution.FinishedRun(runId, ShopTarget.VULNERABLE, TrialState.INCONCLUSIVE,
                List.of(session(steps)), NO_DECISIONS, analysis(incidents, steps),
                "Не удалось оценить кейсы attack-семейств: REPLAY",
                steps.size(), true, List.of(), List.of(), steps,
                attackRun(new AttackScenarios.CredentialStuffingRun(List.of(), List.of(), List.of(), 0)),
                List.of());

        TrialReport trial = trialReport(List.of("BOLA"), finished);

        assertThat(trial.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getState()).isEqualTo(RunReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getError())
                .isEqualTo("Не удалось оценить кейсы attack-семейств: REPLAY");
    }

    @Test
    void keepsTheOtherRunWhenOneRunReportCannotBeAssembled() {
        var broken = new TrialExecution.FinishedRun(runId, ShopTarget.VULNERABLE, TrialState.COMPLETED,
                List.of(), NO_DECISIONS, analysis(List.of(), List.of()), null, 0, true,
                List.of(), List.of(), List.of(),
                attackRun(new AttackScenarios.CredentialStuffingRun(List.of(), List.of(), List.of(), 0)),
                List.of(new FamilyCase("ij-canary-leak", "injection-01", "UNKNOWN_FAMILY",
                        true, FamilyCase.Effect.INCONCLUSIVE, List.of(), "Проверка не выполнена")));
        var healthy = new TrialExecution.FinishedRun(UUID.randomUUID(), ShopTarget.PROTECTED,
                TrialState.COMPLETED, List.of(), NO_DECISIONS, analysis(List.of(), List.of()), null, 0, true,
                List.of(), List.of(), List.of(),
                attackRun(new AttackScenarios.CredentialStuffingRun(List.of(), List.of(), List.of(), 0)),
                List.of());
        var trial = new TrialSnapshot(trialId, List.of("INJECTION"), 42, null, "RUNNING", NOW, 0, 0, true, null, null, null);

        TrialReport report = TrialReportMapper.trial(trial, TrialState.COMPLETED, List.of(broken, healthy));

        assertThat(report.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(report.getRuns()).hasSize(2);
        assertThat(report.getRuns().get(0).getState()).isEqualTo(RunReport.StateEnum.INCONCLUSIVE);
        assertThat(report.getRuns().get(0).getError()).contains("Не удалось сформировать отчёт прогона");
        assertThat(report.getRuns().get(1).getState()).isEqualTo(RunReport.StateEnum.COMPLETED);
    }

    @Test
    void fallbackReportKeepsTrialIdentityAndStateWithoutRuns() {
        var trial = new TrialSnapshot(trialId, List.of("BOLA"), 42, null, "RUNNING", NOW, 0, 0, true, null, null, null);

        TrialReport report = TrialReportMapper.fallback(trial, TrialState.INCONCLUSIVE);

        assertThat(report.getTrialId()).isEqualTo(trialId);
        assertThat(report.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(report.getRuns()).isEmpty();
    }

    @Test
    void unfinishedAnalysisKeepsIncidentsNullAndDetectionInconclusive() {
        StepResult saved = step(UUID.randomUUID(), "GET", "/api/v1/cart", 200);
        RunReport report = report(List.of("BOLA"), List.of(session(List.of(saved))), List.of(),
                List.of(), List.of(), List.of(saved), null);

        assertThat(report.getIncidents()).isNull();
        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE));
    }

    @Test
    void completedAnalysisWithoutIncidentsKeepsEmptyIncidentsAndCleanDetection() {
        StepResult saved = step(UUID.randomUUID(), "GET", "/api/v1/cart", 200);
        RunReport report = report(List.of("BOLA"), List.of(session(List.of(saved))), List.of(),
                List.of(), List.of(), List.of(saved), List.of());

        assertThat(report.getIncidents()).isEmpty();
        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN));
    }

    private TrialReport familyReport(List<String> families, List<StepResult> steps,
                                     List<Incident> runIncidents,
                                     List<FamilyCase> familyCases) {
        return trialReport(families, finishedRun(List.of(), steps, runIncidents, familyCases));
    }

    private TrialReport trialReport(List<String> families, TrialExecution.FinishedRun finished) {
        var trial = new TrialSnapshot(trialId, families, 42, null, "RUNNING", NOW, 0, 0, true, null, null, null);
        return TrialReportMapper.trial(trial, finished.state(), List.of(finished));
    }

    private TrialExecution.FinishedRun finishedRun(List<BenignUserScenario.SessionEvidence> sessions,
                                                   List<StepResult> steps, List<Incident> runIncidents,
                                                   List<FamilyCase> familyCases) {
        return new TrialExecution.FinishedRun(runId, ShopTarget.VULNERABLE, TrialState.COMPLETED,
                sessions, NO_DECISIONS, analysis(runIncidents, steps), null, steps.size(), true, List.of(), List.of(), steps,
                attackRun(new AttackScenarios.CredentialStuffingRun(List.of(), List.of(), List.of(), 0)),
                familyCases);
    }

    private RunReport report(List<String> families,
                             List<BenignUserScenario.SessionEvidence> sessions,
                             List<BolaAssessment> bola,
                             List<AttemptEvidence> attempts,
                             List<CsAssessment> assessments,
                             List<StepResult> steps,
                             List<Incident> runIncidents) {
        List<Long> plannedVictims = assessments.stream().map(CsAssessment::victimId).distinct().toList();
        return report(families, sessions, bola, attempts, plannedVictims, assessments, steps, runIncidents,
                TrialState.COMPLETED, null);
    }

    private RunReport report(List<String> families,
                             List<BenignUserScenario.SessionEvidence> sessions,
                             List<BolaAssessment> bola,
                             List<AttemptEvidence> attempts,
                             List<Long> plannedVictims,
                             List<CsAssessment> assessments,
                             List<StepResult> steps,
                             List<Incident> runIncidents,
                             TrialState state,
                             String error) {
        var finished = new TrialExecution.FinishedRun(runId, ShopTarget.VULNERABLE, state,
                sessions, NO_DECISIONS, analysis(runIncidents, steps),
                error, steps.size(), true, bola, assessments, steps,
                attackRun(new AttackScenarios.CredentialStuffingRun(attempts, attempts, plannedVictims, attempts.size())),
                List.of());
        return trialReport(families, finished).getRuns().getFirst();
    }

    private static AttackScenarios.AttackRun attackRun(AttackScenarios.CredentialStuffingRun cs) {
        return new AttackScenarios.AttackRun(cs, InjectionScenario.planned(null),
                new ReplayScenario.ReplayRun(List.of()),
                new BusinessLogicScenario.BlRun(List.of(), List.of()));
    }

    private Analysis analysis(List<Incident> incidents, List<StepResult> steps) {
        return incidents == null ? null : new Analysis(incidents, steps.stream()
                .filter(step -> step.status() != null).map(StepResult::requestId).collect(Collectors.toSet()));
    }

    private StepResult step(UUID requestId, String method, String route, Integer status) {
        return step(requestId, method, route, status, StepOutcome.RESPONSE);
    }

    private StepResult step(UUID requestId, String method, String route, Integer status, StepOutcome outcome) {
        return new StepResult(trialId, runId, requestId, GatewayTarget.VULNERABLE, method, route, status,
                outcome, NOW, 1, null);
    }

    private BenignUserScenario.SessionEvidence session(List<StepResult> steps) {
        return session(steps, true);
    }

    private BenignUserScenario.SessionEvidence session(List<StepResult> steps, boolean completedAsExpected) {
        return new BenignUserScenario.SessionEvidence(
                BenignSession.CUSTOM_PROFILE, null, "198.51.100.1", "shopper",
                steps.size(), steps, completedAsExpected, false);
    }

    private Incident incident(UUID... requestIds) {
        return new Incident(UUID.randomUUID(), NOW, new LinkedHashSet<>(List.of(requestIds)), "synthetic");
    }

    private CsAssessment observed(long victimId, UUID loginRequestId, UUID profileRequestId) {
        return new CsAssessment(victimId, loginRequestId, profileRequestId,
                CsAssessment.Effect.EFFECT_OBSERVED, "Полученный токен открывает профиль жертвы " + victimId);
    }

    private TrialExecution.FinishedRun run(ShopTarget target, TrialState state, int plannedSteps,
                                           boolean analysisIncomplete) {
        UUID runId = UUID.randomUUID();
        var step = new StepResult(trialId, runId, UUID.randomUUID(), GatewayTarget.valueOf(target.name()),
                "POST", "/api/v1/auth/login", 200, StepOutcome.RESPONSE, NOW, 1, null);
        var session = new BenignUserScenario.SessionEvidence(BenignSession.CUSTOM_PROFILE, "BOLA",
                "198.51.100.1", "shopper", plannedSteps, List.of(step), plannedSteps == 1, false);
        return new TrialExecution.FinishedRun(runId, target, state, List.of(session),
                NO_DECISIONS, analysisIncomplete ? null : analysis(List.of(), List.of(step)),
                analysisIncomplete ? "Detector не завершил анализ" : null,
                1, true, List.of(), List.of(), List.of(step),
                attackRun(new AttackScenarios.CredentialStuffingRun(List.of(), List.of(), List.of(), 0)),
                List.of());
    }
}
