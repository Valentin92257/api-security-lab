package lab.control.trial;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.control.fixture.ShopTarget;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.GatewayTarget;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BenignTrialReportTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-14T12:00:00Z");

    private final UUID trialId = UUID.randomUUID();
    private final TrialSnapshot trial = new TrialSnapshot(trialId, List.of("BOLA"), 42, 42,
            "RUNNING", NOW, 0, 0, false, null);

    @Test
    void includesResultsOfBothCompletedModes() {
        var vulnerable = run(ShopTarget.VULNERABLE, TrialState.COMPLETED, 1, false);
        var protectedRun = run(ShopTarget.PROTECTED, TrialState.COMPLETED, 1, false);

        TrialReport report = BenignTrialReport.trial(trial, TrialState.COMPLETED,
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

        TrialReport report = BenignTrialReport.trial(trial, TrialState.INCONCLUSIVE, List.of(unfinished));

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

        TrialReport report = BenignTrialReport.trial(trial, TrialState.CANCELLED, List.of(cancelled));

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

    private TrialExecution.FinishedRun run(ShopTarget target, TrialState state, int plannedSteps,
                                           boolean analysisIncomplete) {
        UUID runId = UUID.randomUUID();
        var step = new StepResult(trialId, runId, UUID.randomUUID(), GatewayTarget.valueOf(target.name()),
                "POST", "/api/v1/auth/login", 200, StepOutcome.RESPONSE, NOW, 1, null);
        var session = new BenignUserScenario.SessionEvidence("198.51.100.1", "shopper", plannedSteps, List.of(step));
        return new TrialExecution.FinishedRun(runId, target, state, List.of(session),
                analysisIncomplete ? null : List.of(), analysisIncomplete ? "Detector не завершил анализ" : null,
                1, true);
    }
}
