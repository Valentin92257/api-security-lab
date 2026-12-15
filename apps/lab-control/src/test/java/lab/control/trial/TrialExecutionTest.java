package lab.control.trial;

import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.AnalysisStatus;
import lab.contracts.detector.model.IncidentPage;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.runtime.model.GatewayDecision;
import lab.contracts.runtime.model.GatewayDecisionPage;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.control.fixture.FixtureGenerator;
import lab.control.fixture.PreparedFixture;
import lab.control.fixture.ShopFixtureManager;
import lab.control.result.StepResultRepository;
import lab.control.runner.BenignUserScenario;
import lab.control.runner.GatewayTarget;
import lab.control.runner.RunContext;
import lab.control.runner.RunHandle;
import lab.control.runner.ScenarioRunner;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.web.client.ResourceAccessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TrialExecutionTest {
    @ParameterizedTest
    @ValueSource(strings = {"Gateway", "Detector", "LogDelivery", "LogDeliveryWhileClosing", "CloseTimeout", "Runner"})
    void retainsTheOtherSourceAndEffectWhenOneReadFails(String failingSource) {
        var trials = mock(TrialRepository.class);
        var steps = mock(StepResultRepository.class);
        var fixtures = mock(ShopFixtureManager.class);
        var scenario = mock(BenignUserScenario.class);
        var endpoints = mock(TrialEndpoints.class);
        var trial = new TrialSnapshot(UUID.randomUUID(), List.of("BOLA"), 42, null, "PREPARING",
                OffsetDateTime.now(), 0, 0, false, null);
        var manifest = new FixtureGenerator(new ContractJsonCodec()).generate(42, trial.createdAt().toInstant());
        when(fixtures.generate(42, trial.createdAt().toInstant())).thenReturn(manifest);
        when(fixtures.prepare(manifest)).thenReturn(new PreparedFixture(manifest, Map.of()));
        var gatewayId = UUID.randomUUID();
        var detectorId = UUID.randomUUID();
        var gateway = runtime(gatewayId);
        boolean pendingClose = "LogDeliveryWhileClosing".equals(failingSource);
        boolean deliveryFailed = "LogDelivery".equals(failingSource) || pendingClose;
        boolean runnerNotStopped = "Runner".equals(failingSource);
        if (deliveryFailed) {
            var status = new RuntimeStatus(gatewayId, RuntimeStatus.StateEnum.ERROR, 1)
                    .error("Detector delivery failed");
            when(gateway.closeRun()).thenReturn(new TrialEndpoints.CloseReply(status, !pendingClose),
                    new TrialEndpoints.CloseReply(status, true));
        }
        if ("CloseTimeout".equals(failingSource)) {
            var timeout = new ResourceAccessException("Gateway response timed out", new HttpTimeoutException("close"));
            when(gateway.closeRun()).thenThrow(new TrialEndpoints.CallFailed("Gateway response timed out", true, timeout))
                    .thenReturn(new TrialEndpoints.CloseReply(
                            new RuntimeStatus(gatewayId, RuntimeStatus.StateEnum.CLOSED, 1), true));
        }
        var shop = runtime(UUID.randomUUID());
        when(endpoints.gateway(any())).thenReturn(gateway);
        when(endpoints.shop(any(), any())).thenReturn(shop);
        when(endpoints.prepareAnalysis(any())).thenReturn(new AnalysisStatus(detectorId,
                AnalysisStatus.StateEnum.ACCEPTING, null));
        var id = UUID.randomUUID();
        when(scenario.run(any(), any(), any())).thenAnswer(call -> {
            RunContext context = call.getArgument(0);
            return List.of(new BenignUserScenario.SessionEvidence("192.0.2.1", "user", 1,
                    List.of(step(trial, context.runId(), id))));
        });
        when(steps.findByRun(eq(trial.id()), any(), any())).thenAnswer(call ->
                List.of(step(trial, call.getArgument(1), id)));
        var completed = new AnalysisStatus(detectorId, AnalysisStatus.StateEnum.COMPLETED, Set.of(id));
        when(endpoints.finishAnalysis(any(), any())).thenReturn(completed);
        when(endpoints.analysisStatus(any())).thenReturn(completed);
        var failure = new TrialEndpoints.CallFailed("HTTP 503", true);
        if ("Gateway".equals(failingSource)) {
            when(endpoints.gatewayDecisions(any(), eq(0))).thenThrow(failure);
            when(endpoints.incidents(any(), eq(0))).thenReturn(new IncidentPage(List.of(), 0L));
        } else {
            var decision = new GatewayDecision(id, GatewayDecision.DecisionEnum.FORWARDED).shopStatus(200);
            when(endpoints.gatewayDecisions(any(), eq(0))).thenReturn(
                    new GatewayDecisionPage(gatewayId, 0, 1, true, List.of(decision)));
            when(endpoints.incidents(any(), eq(0))).thenThrow(failure);
        }

        try (var runner = runnerNotStopped ? unconfirmedRunner() : new ScenarioRunner(Duration.ofSeconds(5))) {
            var execution = new TrialExecution(trials, steps, fixtures, runner, scenario, endpoints, Duration.ofSeconds(5));
            try {
                execution.start(trial);
                var report = ArgumentCaptor.forClass(TrialReport.class);
                verify(trials, timeout(5000)).finish(report.capture(), eq(!deliveryFailed && !runnerNotStopped), any());
                assertThat(report.getValue().getState()).isEqualTo(TrialReport.StateEnum.INCONCLUSIVE);
                var run = report.getValue().getRuns().getFirst();
                if (deliveryFailed) {
                    assertThat(run.getError()).contains("Detector delivery failed");
                    verify(gateway, times(pendingClose ? 2 : 1)).closeRun();
                }
                if ("CloseTimeout".equals(failingSource)) {
                    verify(gateway, times(2)).closeRun();
                }
                if (runnerNotStopped) {
                    assertThat(run.getGatewayDecisions()).hasSize(1);
                    assertThat(run.getGatewayDecisionsComplete()).isFalse();
                    return;
                }
                var check = run.getCases().getFirst();
                assertThat(check.getEffect()).isEqualTo(CaseResult.EffectEnum.EFFECT_NOT_OBSERVED);
                if ("Gateway".equals(failingSource)) {
                    assertThat(check.getGatewayDecision()).isEqualTo(CaseResult.GatewayDecisionEnum.UNKNOWN);
                    assertThat(run.getGatewayDecisions()).isNull();
                    assertThat(run.getGatewayDecisionsComplete()).isFalse();
                    assertThat(run.getIncidents()).isEmpty();
                    assertThat(check.getDetection()).isEqualTo(CaseResult.DetectionEnum.CLEAN);
                } else {
                    assertThat(check.getGatewayDecision()).isEqualTo(CaseResult.GatewayDecisionEnum.FORWARDED);
                    assertThat(run.getGatewayDecisions()).hasSize(1);
                    assertThat(run.getGatewayDecisionsComplete()).isTrue();
                    assertThat(run.getIncidents()).isNull();
                    assertThat(check.getDetection()).isEqualTo(CaseResult.DetectionEnum.INCONCLUSIVE);
                }
            } finally {
                execution.stop();
            }
        }
    }

    private static ScenarioRunner unconfirmedRunner() {
        var runner = mock(ScenarioRunner.class);
        var handle = mock(RunHandle.class);
        when(handle.completion()).thenReturn(CompletableFuture.failedFuture(new TimeoutException()));
        when(runner.start(any(), any(), any())).thenReturn(handle);
        return runner;
    }

    private static TrialEndpoints.Runtime runtime(UUID instance) {
        var runtime = mock(TrialEndpoints.Runtime.class);
        when(runtime.prepare(any())).thenReturn(new RuntimeStatus(instance, RuntimeStatus.StateEnum.PREPARED, 0));
        when(runtime.open()).thenReturn(new RuntimeStatus(instance, RuntimeStatus.StateEnum.OPEN, 0));
        when(runtime.closeRun()).thenReturn(new TrialEndpoints.CloseReply(
                new RuntimeStatus(instance, RuntimeStatus.StateEnum.CLOSED, 1), true));
        return runtime;
    }

    private static StepResult step(TrialSnapshot trial, UUID runId, UUID id) {
        return new StepResult(trial.id(), runId, id, GatewayTarget.VULNERABLE, "GET", "/api/v1/products", 200,
                StepOutcome.RESPONSE, trial.createdAt(), 1, null);
    }
}
