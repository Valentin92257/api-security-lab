package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.Incident;
import lab.control.evaluation.BolaAssessment;
import lab.control.evaluation.CsAssessment;
import lab.control.fixture.ShopTarget;
import lab.control.runner.*;
import lab.control.runner.CredentialStuffingScenario.AttemptEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.OffsetDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class TrialReportMapperTest {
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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(attempts).csAssessments(assessments).steps(steps)
                .incidents(List.of(merged)).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .sessions(sessions).steps(allSteps)
                .incidents(List.of(incident(natFail))).build();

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

        RunReport firstOrder = runOf(List.of("BOLA", "CREDENTIAL_STUFFING"))
                .sessions(List.of(csSession, shopperSession))
                .steps(List.of(csStep, shopperStep)).build();
        RunReport shiftedOrder = runOf(List.of("BOLA", "CREDENTIAL_STUFFING"))
                .sessions(List.of(csSession, bolaSession, shopperSession))
                .steps(List.of(csStep, bolaStep, shopperStep)).build();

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

        RunReport report = runOf(List.of("BOLA"))
                .sessions(List.of(fullWithFinal409, abortedWithSkippedStep))
                .steps(List.of(loginOk, checkout409, skippedLogin, skipped409)).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .sessions(sessions).steps(steps)
                .incidents(List.of(incident(login, cart))).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(attempts).csAssessments(assessments).steps(steps)
                .incidents(List.of(incident(okLogin, UUID.randomUUID()))).build();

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
        RunReport report = runOf(List.of("BOLA"))
                .sessions(List.of(session(steps))).steps(steps)
                .incidents(List.of(incident(saved.requestId(), UUID.randomUUID()))).build();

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
        RunReport report = runOf(List.of("BOLA", "REPLAY"))
                .sessions(sessions).steps(List.of(completed, interrupted))
                .state(TrialState.CANCELLED).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(attempts).csAssessments(assessments).steps(steps)
                .incidents(List.of(incident(UUID.randomUUID()))).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(attempts).csAssessments(assessments).steps(steps).build();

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

        RunReport report = runOf(List.of("BOLA")).bola(bola).steps(steps).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(attempts).csAssessments(assessments).steps(steps).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(attempts).plannedVictims(List.of(101L, 102L, 103L)).steps(steps)
                .incidents(List.of(detected)).state(TrialState.CANCELLED).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(attempts).plannedVictims(List.of(101L, 102L, 103L)).steps(steps)
                .state(TrialState.INCONCLUSIVE).error("Выполнение прогона прервано").build();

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
        RunReport report = runOf(List.of("CREDENTIAL_STUFFING")).target(target).state(TrialState.CANCELLED)
                .csAttempts(attempts).csAssessments(assessed).plannedVictims(victims)
                .plannedAttempts(200).steps(steps).build();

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

        var report = runOf(List.of("CREDENTIAL_STUFFING"))
                .csAttempts(List.of(attempt)).csAssessments(List.of(observed(101L, login, profile)))
                .steps(List.of(step(login, "POST", "/api/v1/auth/login", 200),
                        step(profile, "GET", "/api/v1/users/101", 200)))
                .incidents(List.of(incident)).build();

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
        List<StepResult> steps = List.of(
                step(attackRequest, "POST", "/api/v1/orders", 201),
                step(controlRequest, "POST", "/api/v1/orders", 201));
        List<lab.control.evaluation.FamilyCase> familyCases = List.of(
                new lab.control.evaluation.FamilyCase("rp-same-request", "replay-01", "REPLAY",
                        true, lab.control.evaluation.FamilyCase.Effect.EFFECT_OBSERVED,
                        List.of(attackRequest), "Повтор создал второй заказ"),
                new lab.control.evaluation.FamilyCase("rp-benign-retry", "replay-01-control", "REPLAY",
                        false, lab.control.evaluation.FamilyCase.Effect.EFFECT_NOT_OBSERVED,
                        List.of(controlRequest), "Повтор вернул прежний заказ"));

        RunReport report = runOf(List.of("REPLAY")).steps(steps)
                .incidents(List.of(incident(attackRequest))).familyCases(familyCases).build();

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
        List<StepResult> steps = List.of(
                step(attackRequest, "POST", "/api/v1/orders", 201),
                step(controlRequest, "POST", "/api/v1/orders", 201));
        List<lab.control.evaluation.FamilyCase> familyCases = List.of(
                new lab.control.evaluation.FamilyCase("rp-same-request", "replay-01", "REPLAY",
                        true, lab.control.evaluation.FamilyCase.Effect.EFFECT_OBSERVED,
                        List.of(attackRequest), "Повтор создал второй заказ"),
                new lab.control.evaluation.FamilyCase("rp-benign-retry", "replay-01-control", "REPLAY",
                        false, lab.control.evaluation.FamilyCase.Effect.EFFECT_NOT_OBSERVED,
                        List.of(controlRequest), "Повтор вернул прежний заказ"));

        RunReport report = runOf(List.of("REPLAY")).steps(steps)
                .incidents(List.of(incident(controlRequest))).familyCases(familyCases).build();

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
        List<lab.control.evaluation.FamilyCase> familyCases = List.of(
                new lab.control.evaluation.FamilyCase("ij-canary-leak", "injection-01", "INJECTION",
                        true, lab.control.evaluation.FamilyCase.Effect.INCONCLUSIVE,
                        List.of(), "Проверка не выполнена"));

        RunReport report = runOf(List.of("INJECTION")).familyCases(familyCases).build();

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

        RunReport report = runOf(List.of("CREDENTIAL_STUFFING"))
                .sessions(List.of(session(List.of(steps.getLast()))))
                .csAttempts(attempts).csAssessments(assessments).steps(steps)
                .incidents(List.of(incident(benignStepId, login))).build();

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

        TrialReport trial = runOf(List.of("BOLA"))
                .sessions(List.of(session(steps))).steps(steps).incidents(incidents).buildTrial();

        assertThat(trial.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getState()).isEqualTo(RunReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getError()).contains("incidentId");
    }

    @Test
    void mixedLabelsInOneEpisodeDoNotPublishTheReportAsCompleted() {
        UUID attackRequest = UUID.randomUUID();
        UUID controlRequest = UUID.randomUUID();
        List<StepResult> steps = List.of(
                step(attackRequest, "POST", "/api/v1/orders", 201),
                step(controlRequest, "POST", "/api/v1/orders", 201));
        List<lab.control.evaluation.FamilyCase> familyCases = List.of(
                new lab.control.evaluation.FamilyCase("rp-same-request", "replay-01", "REPLAY",
                        true, lab.control.evaluation.FamilyCase.Effect.EFFECT_OBSERVED,
                        List.of(attackRequest), "Повтор создал второй заказ"),
                new lab.control.evaluation.FamilyCase("rp-benign-retry", "replay-01", "REPLAY",
                        false, lab.control.evaluation.FamilyCase.Effect.EFFECT_NOT_OBSERVED,
                        List.of(controlRequest), "Повтор вернул прежний заказ"));

        TrialReport trial = runOf(List.of("REPLAY")).steps(steps).familyCases(familyCases).buildTrial();

        assertThat(trial.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getError()).contains("Эпизод replay-01");
    }

    @Test
    void caseWithUnknownRequestIdDoesNotPublishTheReportAsCompleted() {
        UUID known = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();
        List<StepResult> steps = List.of(step(known, "GET", "/api/v1/products", 200));
        List<lab.control.evaluation.FamilyCase> familyCases = List.of(
                new lab.control.evaluation.FamilyCase("ij-canary-leak", "injection-01", "INJECTION",
                        true, lab.control.evaluation.FamilyCase.Effect.EFFECT_OBSERVED,
                        List.of(known), "Утечка"),
                new lab.control.evaluation.FamilyCase("ij-literal-percent", "injection-01-control",
                        "INJECTION", false, lab.control.evaluation.FamilyCase.Effect.EFFECT_NOT_OBSERVED,
                        List.of(unknown), "Контроль"));

        TrialReport trial = runOf(List.of("INJECTION")).steps(steps).familyCases(familyCases).buildTrial();

        assertThat(trial.getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
        assertThat(trial.getRuns().getFirst().getError()).contains("неизвестный requestId");
    }

    @Test
    void reportIntegrityRejectsVerdictsThatContradictEpisodeLabels() {
        var benignCase = new RunAssessment.AssessedCase("rp-benign", "ep-ben", "REPLAY", false,
                CaseResult.EffectEnum.EFFECT_NOT_OBSERVED, Set.of(), "r", CaseResult.DetectionEnum.CLEAN);
        var attackCase = new RunAssessment.AssessedCase("rp-attack", "ep-attack", "REPLAY", true,
                CaseResult.EffectEnum.EFFECT_OBSERVED, Set.of(), "r", CaseResult.DetectionEnum.DETECTED);
        var truePositiveWithoutAttack = new RunAssessment.AssessedIncident(incident(),
                IncidentAssessment.VerdictEnum.TRUE_POSITIVE, Set.of("ep-ben"), "r");
        var falsePositiveWithAttack = new RunAssessment.AssessedIncident(incident(),
                IncidentAssessment.VerdictEnum.FALSE_POSITIVE, Set.of("ep-attack"), "r");
        var matchedUnknownEpisode = new RunAssessment.AssessedIncident(incident(),
                IncidentAssessment.VerdictEnum.TRUE_POSITIVE, Set.of("ep-attack", "ep-ghost"), "r");

        var finished = runOf(List.of("REPLAY")).steps(List.of()).finished();
        var assessed = new RunAssessment.Result(List.of(benignCase, attackCase),
                List.of(truePositiveWithoutAttack, falsePositiveWithAttack, matchedUnknownEpisode));

        assertThat(ReportIntegrity.problems(finished, assessed)).hasSize(3);
    }

    @Test
    void unfinishedAnalysisKeepsIncidentsNullAndDetectionInconclusive() {
        StepResult saved = step(UUID.randomUUID(), "GET", "/api/v1/cart", 200);
        RunReport report = runOf(List.of("BOLA"))
                .sessions(List.of(session(List.of(saved)))).steps(List.of(saved))
                .analysisIncomplete().build();

        assertThat(report.getIncidents()).isNull();
        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE));
    }

    @Test
    void completedAnalysisWithoutIncidentsKeepsEmptyIncidentsAndCleanDetection() {
        StepResult saved = step(UUID.randomUUID(), "GET", "/api/v1/cart", 200);
        RunReport report = runOf(List.of("BOLA"))
                .sessions(List.of(session(List.of(saved)))).steps(List.of(saved)).build();

        assertThat(report.getIncidents()).isEmpty();
        assertThat(report.getCases()).singleElement().satisfies(caseResult ->
                assertThat(caseResult.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN));
    }

    private RunBuilder runOf(List<String> families) {
        return new RunBuilder(families);
    }

    /**
     * Тестовая фикстура прогона: конструирует FinishedRun только с данными,
     * которые нужны конкретному тесту; остальные поля получают значения по умолчанию.
     */
    private final class RunBuilder {
        private final List<String> families;
        private ShopTarget target = ShopTarget.VULNERABLE;
        private TrialState state = TrialState.COMPLETED;
        private String error;
        private List<BenignUserScenario.SessionEvidence> sessions = List.of();
        private List<Incident> incidents = List.of();
        private List<BolaAssessment> bola = List.of();
        private List<CsAssessment> csAssessments = List.of();
        private List<AttemptEvidence> csAttempts = List.of();
        private List<Long> plannedVictims;
        private int plannedAttempts = -1;
        private List<StepResult> steps = List.of();
        private List<lab.control.evaluation.FamilyCase> familyCases = List.of();

        private RunBuilder(List<String> families) {
            this.families = families;
        }

        RunBuilder target(ShopTarget value) {
            target = value;
            return this;
        }

        RunBuilder state(TrialState value) {
            state = value;
            return this;
        }

        RunBuilder error(String value) {
            error = value;
            return this;
        }

        RunBuilder sessions(List<BenignUserScenario.SessionEvidence> value) {
            sessions = value;
            return this;
        }

        RunBuilder incidents(List<Incident> value) {
            incidents = value;
            return this;
        }

        RunBuilder analysisIncomplete() {
            incidents = null;
            return this;
        }

        RunBuilder bola(List<BolaAssessment> value) {
            bola = value;
            return this;
        }

        RunBuilder csAssessments(List<CsAssessment> value) {
            csAssessments = value;
            return this;
        }

        RunBuilder csAttempts(List<AttemptEvidence> value) {
            csAttempts = value;
            return this;
        }

        RunBuilder plannedVictims(List<Long> value) {
            plannedVictims = value;
            return this;
        }

        RunBuilder plannedAttempts(int value) {
            plannedAttempts = value;
            return this;
        }

        RunBuilder steps(List<StepResult> value) {
            steps = value;
            return this;
        }

        RunBuilder familyCases(List<lab.control.evaluation.FamilyCase> value) {
            familyCases = value;
            return this;
        }

        RunReport build() {
            return buildTrial().getRuns().getFirst();
        }

        TrialReport buildTrial() {
            var trial = new TrialSnapshot(trialId, families, 42, null, "RUNNING", NOW, 0, 0, true, null);
            return TrialReportMapper.trial(trial, state, List.of(finished()));
        }

        TrialExecution.FinishedRun finished() {
            List<Long> victims = plannedVictims != null ? plannedVictims
                    : csAssessments.stream().map(CsAssessment::victimId).distinct().toList();
            var cs = new AttackScenarios.CredentialStuffingRun(csAttempts, csAttempts, victims,
                    plannedAttempts >= 0 ? plannedAttempts : csAttempts.size());
            return new TrialExecution.FinishedRun(runId, target, state, sessions, incidents,
                    error, steps.size(), true, bola, csAssessments, steps, attackRun(cs), familyCases);
        }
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
