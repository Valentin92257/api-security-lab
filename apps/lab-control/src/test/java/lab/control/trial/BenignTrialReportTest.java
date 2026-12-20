package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.Incident;
import lab.control.evaluation.BolaAssessment;
import lab.control.evaluation.CsAssessment;
import lab.control.evaluation.FamilyCase;
import lab.control.fixture.ShopTarget;
import lab.control.runner.*;
import lab.control.runner.CredentialStuffingScenario.AttemptEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.OffsetDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class BenignTrialReportTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-14T12:00:00Z");

    private final UUID trialId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();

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
    void keepsConfirmedDetectionWhenAnIncidentAlsoContainsAnUnknownRequest() {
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
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.DETECTED));
        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.TRUE_POSITIVE);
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

    @ParameterizedTest
    @EnumSource(ShopTarget.class)
    void doesNotMarkAnUnfinishedCampaignAsMissedAfterAllVictimsWereAssessed(ShopTarget target) {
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
        var snapshot = new TrialSnapshot(trialId, List.of("CREDENTIAL_STUFFING"), 42, 42,
                "RUNNING", NOW, 0, 0, false, null);
        var finished = new TrialExecution.FinishedRun(runId, target, TrialState.CANCELLED,
                List.of(), List.of(), null, steps.size(), true, List.of(), assessed, steps,
                attackRun(new AttackScenarios.CredentialStuffingRun(attempts, attempts, victims, 200)),
                List.of());

        var report = BenignTrialReport.trial(snapshot, TrialState.CANCELLED, List.of(finished));

        assertThat(report.getRuns().getFirst().getCases()).hasSize(3).allSatisfy(result -> {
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

    @Test
    void mapsFamilyAttackAndBenignCasesToSeparateEpisodesWithDetection() {
        UUID attackRequest = UUID.randomUUID();
        UUID controlRequest = UUID.randomUUID();
        RunReport report = pairedReport(attackRequest, controlRequest, "replay-01-control",
                List.of(incident(attackRequest))).getRuns().getFirst();

        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.TRUE_POSITIVE);
            assertThat(incident.getMatchedEpisodeIds()).containsExactly("replay-01");
        });
        assertThat(report.getCases()).hasSize(2).allSatisfy(caseResult -> {
            assertThat(caseResult.getFamily()).isEqualTo(CaseResult.FamilyEnum.REPLAY);
        });
        assertThat(report.getCases()).filteredOn(caseResult -> caseResult.getLabel() == CaseResult.LabelEnum.ATTACK)
                .singleElement().satisfies(caseResult -> {
                    assertThat(caseResult.getEpisodeId()).isEqualTo("replay-01");
                    assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.DETECTED);
                    assertThat(caseResult.getEffect()).isEqualTo(CaseResult.EffectEnum.EFFECT_OBSERVED);
                    assertThat(caseResult.getRequestIds()).containsExactly(attackRequest);
                });
        assertThat(report.getCases()).filteredOn(caseResult -> caseResult.getLabel() == CaseResult.LabelEnum.BENIGN)
                .singleElement().satisfies(caseResult -> {
                    assertThat(caseResult.getEpisodeId()).isEqualTo("replay-01-control");
                    assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN);
                    assertThat(caseResult.getRequestIds()).containsExactly(controlRequest);
                });
    }

    @Test
    void familyControlIncidentIsAFalsePositiveForTheControlEpisode() {
        UUID attackRequest = UUID.randomUUID();
        UUID controlRequest = UUID.randomUUID();
        RunReport report = pairedReport(attackRequest, controlRequest, "replay-01-control",
                List.of(incident(controlRequest))).getRuns().getFirst();

        assertThat(report.getIncidents()).singleElement().satisfies(incident -> {
            assertThat(incident.getVerdict()).isEqualTo(IncidentAssessment.VerdictEnum.FALSE_POSITIVE);
            assertThat(incident.getMatchedEpisodeIds()).containsExactly("replay-01-control");
        });
        assertThat(report.getCases()).filteredOn(caseResult -> caseResult.getLabel() == CaseResult.LabelEnum.ATTACK)
                .singleElement().satisfies(caseResult ->
                        assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.MISSED));
        assertThat(report.getCases()).filteredOn(caseResult -> caseResult.getLabel() == CaseResult.LabelEnum.BENIGN)
                .singleElement().satisfies(caseResult ->
                        assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.FALSE_POSITIVE));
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

    private TrialReport familyReport(List<String> families, List<StepResult> steps,
                                     List<Incident> runIncidents,
                                     List<FamilyCase> familyCases) {
        var trial = new TrialSnapshot(trialId, families, 42, null, "RUNNING", NOW, 0, 0, true, null);
        var finished = new TrialExecution.FinishedRun(runId, ShopTarget.VULNERABLE, TrialState.COMPLETED,
                List.of(), runIncidents, null, steps.size(), true, List.of(), List.of(), steps,
                attackRun(new AttackScenarios.CredentialStuffingRun(List.of(), List.of(), List.of(), 0)),
                familyCases);
        return BenignTrialReport.trial(trial, TrialState.COMPLETED, List.of(finished));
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
        var trial = new TrialSnapshot(trialId, families, 42, null, "RUNNING", NOW, 0, 0, true, null);
        var finished = new TrialExecution.FinishedRun(runId, ShopTarget.VULNERABLE, state,
                sessions, runIncidents, error, steps.size(), true, bola, assessments, steps,
                attackRun(new AttackScenarios.CredentialStuffingRun(attempts, attempts, plannedVictims, attempts.size())),
                List.of());
        TrialReport report = BenignTrialReport.trial(trial, state, List.of(finished));
        return report.getRuns().getFirst();
    }

    private static AttackScenarios.AttackRun attackRun(AttackScenarios.CredentialStuffingRun cs) {
        return new AttackScenarios.AttackRun(cs, InjectionScenario.planned(null),
                new ReplayScenario.ReplayRun(List.of()),
                new BusinessLogicScenario.BlRun(List.of(), List.of()));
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
}
