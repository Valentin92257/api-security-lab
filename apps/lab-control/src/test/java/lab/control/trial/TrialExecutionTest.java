package lab.control.trial;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.AnalysisStatus;
import lab.contracts.detector.model.IncidentPage;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.control.evaluation.BolaEvaluator;
import lab.control.evaluation.BusinessLogicEvaluator;
import lab.control.evaluation.CredentialStuffingEvaluator;
import lab.control.evaluation.InjectionEvaluator;
import lab.control.evaluation.ReplayEvaluator;
import lab.control.fixture.FixtureGenerator;
import lab.control.fixture.PreparedFixture;
import lab.control.fixture.ShopFixtureManager;
import lab.control.fixture.ShopTarget;
import lab.control.result.BolaAssessmentRepository;
import lab.control.result.StepResultRepository;
import lab.control.runner.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TrialExecutionTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-14T12:00:00Z");

    @ParameterizedTest
    @CsvSource({"VULNERABLE,false", "PROTECTED,false", "VULNERABLE,true", "PROTECTED,true"})
    void preservesBolaCasesWhenCancelledOrAssessmentSaveFails(ShopTarget interruptedTarget,
                                                            boolean failAssessmentSave) {
        var codec = new ContractJsonCodec();
        var manifest = new FixtureGenerator(codec).generate(42, NOW.toInstant());
        var fixture = new PreparedFixture(manifest, Map.of());
        var trialId = UUID.randomUUID();
        var trial = new TrialSnapshot(trialId, List.of("BOLA"), 42, 42,
                "PREPARING", NOW, 0, 0, false, null);
        var trials = mock(TrialRepository.class);
        var steps = mock(StepResultRepository.class);
        var assessments = mock(BolaAssessmentRepository.class);
        if (failAssessmentSave) {
            doThrow(new IllegalStateException("Assessment storage unavailable")).when(assessments)
                    .save(eq(trialId), any(), eq(GatewayTarget.valueOf(interruptedTarget.name())), any());
        }
        var fixtures = mock(ShopFixtureManager.class);
        var runner = mock(ScenarioRunner.class);
        var scenario = mock(BenignUserScenario.class);
        var attacks = new AttackScenarios(mock(BolaScenario.class), mock(CredentialStuffingScenario.class),
                mock(InjectionScenario.class), mock(ReplayScenario.class), mock(BusinessLogicScenario.class));
        var endpoints = mock(TrialEndpoints.class);
        var gateway = runtime();
        var shop = runtime();
        var detectorInstance = UUID.randomUUID();
        var startedRuns = new AtomicInteger();
        Map<UUID, List<StepResult>> saved = new ConcurrentHashMap<>();

        when(fixtures.generate(42, NOW.toInstant())).thenReturn(manifest);
        when(fixtures.prepare(manifest)).thenReturn(fixture);
        when(scenario.run(any(), any(), any())).thenAnswer(invocation -> {
            List<BenignSession> plannedSessions = invocation.getArgument(2);
            return plannedSessions.stream()
                    .map(s -> new BenignUserScenario.SessionEvidence(
                            s.profile(), s.family(), s.clientIp(), "shopper", 0, List.of(), true, false))
                    .toList();
        });
        when(endpoints.gateway(any())).thenReturn(gateway);
        when(endpoints.shop(any(), any())).thenReturn(shop);
        when(endpoints.prepareAnalysis(any())).thenReturn(
                new AnalysisStatus(detectorInstance, AnalysisStatus.StateEnum.ACCEPTING, Set.of()));
        when(steps.findByRun(eq(trialId), any(), any())).thenAnswer(invocation -> {
            UUID runId = invocation.getArgument(1);
            GatewayTarget target = invocation.getArgument(2);
            return saved.computeIfAbsent(runId, _ -> {
                var victim = manifest.bola().victimOrders().getFirst();
                boolean vulnerable = target == GatewayTarget.VULNERABLE;
                return List.of(new StepResult(trialId, runId, UUID.randomUUID(), target, "GET",
                        "/api/v1/orders/" + victim.id(), vulnerable ? 200 : 404, StepOutcome.RESPONSE, NOW, 1,
                        vulnerable ? OrderEvidence.from(codec.jsonMapper().readTree(victim.responseBody())) : null));
            });
        });
        when(endpoints.finishAnalysis(any(), any())).thenAnswer(invocation -> {
            UUID runId = invocation.getArgument(0);
            Set<UUID> observed = saved.get(runId).stream().map(StepResult::requestId).collect(Collectors.toSet());
            return new AnalysisStatus(detectorInstance, AnalysisStatus.StateEnum.COMPLETED, observed);
        });
        when(endpoints.analysisStatus(any())).thenReturn(
                new AnalysisStatus(detectorInstance, AnalysisStatus.StateEnum.COMPLETED, Set.of()));
        when(endpoints.incidents(any(), eq(0))).thenReturn(new IncidentPage(List.of(), 0L));
        when(runner.start(eq(trialId), any(), any())).thenAnswer(invocation -> {
            UUID runId = invocation.getArgument(1);
            Consumer<RunContext> workload = invocation.getArgument(2);
            workload.accept(new RunContext(trialId, runId, Duration.ofMinutes(1)));
            ShopTarget target = ShopTarget.values()[startedRuns.getAndIncrement()];
            var outcome = target == interruptedTarget && !failAssessmentSave
                    ? RunOutcome.CANCELLED : RunOutcome.COMPLETED;
            var handle = mock(RunHandle.class);
            when(handle.completion()).thenReturn(CompletableFuture.completedFuture(
                    new RunResult(trialId, runId, outcome, 0, List.of())));
            return handle;
        });

        var execution = new TrialExecution(trials, steps, fixtures, runner, scenario, new BenignSessionGenerator(),
                attacks, new BolaEvaluator(steps, codec), assessments,
                new CredentialStuffingEvaluator(),
                new InjectionEvaluator(), new ReplayEvaluator(), new BusinessLogicEvaluator(),
                endpoints, Duration.ofMinutes(1));
        try {
            execution.start(trial);

            var report = ArgumentCaptor.forClass(TrialReport.class);
            verify(trials, timeout(3000)).finish(report.capture(), eq(true), any());
            assertThat(report.getValue().getState()).isEqualTo(failAssessmentSave
                    ? TrialReport.StateEnum.INCONCLUSIVE : TrialReport.StateEnum.CANCELLED);
            RunReport interrupted = report.getValue().getRuns().getLast();
            assertThat(interrupted.getMode().name()).isEqualTo(interruptedTarget.name());
            assertThat(interrupted.getState()).isEqualTo(failAssessmentSave
                    ? RunReport.StateEnum.INCONCLUSIVE : RunReport.StateEnum.CANCELLED);
            if (failAssessmentSave) {
                assertThat(interrupted.getError()).isNotBlank();
            } else {
                assertThat(interrupted.getError()).isNull();
            }
            var completed = saved.get(interrupted.getRunId()).getFirst();
            assertThat(interrupted.getCases()).filteredOn(result -> result.getRequestIds().contains(completed.requestId()))
                    .singleElement().satisfies(result -> {
                        assertThat(result.getLabel()).isEqualTo(CaseResult.LabelEnum.ATTACK);
                        assertThat(result.getEffect()).isEqualTo(interruptedTarget == ShopTarget.VULNERABLE
                                ? CaseResult.EffectEnum.EFFECT_OBSERVED : CaseResult.EffectEnum.EFFECT_NOT_OBSERVED);
                    });
            assertThat(interrupted.getCases()).filteredOn(result -> result.getLabel() == CaseResult.LabelEnum.ATTACK
                            && !result.getRequestIds().contains(completed.requestId()))
                    .hasSize(manifest.bola().victimOrders().size() - 1)
                    .allSatisfy(result -> assertThat(result.getEffect()).isEqualTo(CaseResult.EffectEnum.INCONCLUSIVE));
        } finally {
            execution.stop();
        }
    }

    private static TrialEndpoints.Runtime runtime() {
        var endpoint = mock(TrialEndpoints.Runtime.class);
        var instanceId = UUID.randomUUID();
        when(endpoint.prepare(any())).thenReturn(new RuntimeStatus(instanceId, RuntimeStatus.StateEnum.PREPARED, 0));
        when(endpoint.open()).thenReturn(new RuntimeStatus(instanceId, RuntimeStatus.StateEnum.OPEN, 0));
        when(endpoint.closeRun()).thenReturn(new RuntimeStatus(instanceId, RuntimeStatus.StateEnum.CLOSED, 0));
        return endpoint;
    }
}
