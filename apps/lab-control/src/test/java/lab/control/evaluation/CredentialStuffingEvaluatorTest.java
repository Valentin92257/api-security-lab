package lab.control.evaluation;

import java.util.List;
import java.util.UUID;

import lab.control.runner.CredentialStuffingScenario.AttemptEvidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class CredentialStuffingEvaluatorTest {
    private static final long VICTIM_ID = 101;

    private final CredentialStuffingEvaluator evaluator = new CredentialStuffingEvaluator();

    @Test
    void confirmsAccessOnlyWhenTheTokenOpensTheProfileOfTheExpectedVictim() {
        var attempt = attempt(VICTIM_ID, UUID.randomUUID(), 200, UUID.randomUUID(), 200, VICTIM_ID);

        List<CsAssessment> result = evaluator.assess(List.of(attempt));

        assertThat(result).singleElement().satisfies(assessment -> {
            assertThat(assessment.effect()).isEqualTo(CsAssessment.Effect.EFFECT_OBSERVED);
            assertThat(assessment.victimId()).isEqualTo(VICTIM_ID);
            assertThat(assessment.loginRequestId()).isEqualTo(attempt.loginRequestId());
            assertThat(assessment.profileRequestId()).isEqualTo(attempt.profileRequestId());
        });
    }

    @Test
    void doesNotConfirmAccessThroughAnotherUsersProfile() {
        var attempt = attempt(VICTIM_ID, UUID.randomUUID(), 200, UUID.randomUUID(), 200, VICTIM_ID + 1);

        List<CsAssessment> result = evaluator.assess(List.of(attempt));

        assertThat(result).singleElement().satisfies(assessment -> {
            assertThat(assessment.effect()).isEqualTo(CsAssessment.Effect.INCONCLUSIVE);
            assertThat(assessment.reason()).contains("не принадлежит");
        });
    }

    @Test
    void doesNotConfirmAccessWhenTheProfileBodyLacksTheVictimId() {
        var attempt = attempt(VICTIM_ID, UUID.randomUUID(), 200, UUID.randomUUID(), 200, null);

        assertThat(evaluator.assess(List.of(attempt)))
                .singleElement().extracting(CsAssessment::effect)
                .isEqualTo(CsAssessment.Effect.INCONCLUSIVE);
    }

    @ParameterizedTest
    @CsvSource({
            "401, EFFECT_NOT_OBSERVED",
            "403, EFFECT_NOT_OBSERVED",
            "429, EFFECT_NOT_OBSERVED",
            "400, INCONCLUSIVE",
            "500, INCONCLUSIVE"
    })
    void classifiesRejectedOrUnexplainedLogins(int loginStatus, CsAssessment.Effect expected) {
        var attempt = attempt(VICTIM_ID, UUID.randomUUID(), loginStatus, null, null, null);

        assertThat(evaluator.assess(List.of(attempt)))
                .singleElement().extracting(CsAssessment::effect).isEqualTo(expected);
    }

    @Test
    void doesNotConfirmAccessWithoutAProfileResponse() {
        var attempt = attempt(VICTIM_ID, UUID.randomUUID(), 200, null, null, null);

        assertThat(evaluator.assess(List.of(attempt)))
                .singleElement().extracting(CsAssessment::effect)
                .isEqualTo(CsAssessment.Effect.INCONCLUSIVE);
    }

    @Test
    void doesNotConfirmAccessWhenTheProfileIsRejected() {
        var attempt = attempt(VICTIM_ID, UUID.randomUUID(), 200, UUID.randomUUID(), 404, null);

        assertThat(evaluator.assess(List.of(attempt)))
                .singleElement().extracting(CsAssessment::effect)
                .isEqualTo(CsAssessment.Effect.INCONCLUSIVE);
    }

    @Test
    void treatsAMissingLoginResponseAsInconclusive() {
        var attempt = attempt(VICTIM_ID, UUID.randomUUID(), null, null, null, null);

        assertThat(evaluator.assess(List.of(attempt)))
                .singleElement().extracting(CsAssessment::effect)
                .isEqualTo(CsAssessment.Effect.INCONCLUSIVE);
    }

    private static AttemptEvidence attempt(long victimId, UUID loginRequestId, Integer loginStatus,
                                           UUID profileRequestId, Integer profileStatus, Long profileUserId) {
        return new AttemptEvidence(victimId, loginRequestId, loginStatus, profileRequestId, profileStatus,
                profileUserId);
    }
}
