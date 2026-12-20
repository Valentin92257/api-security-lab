package lab.control.trial;

import jakarta.annotation.PreDestroy;
import lab.contracts.detector.model.AnalysisStatus;
import lab.contracts.detector.model.FinishAnalysisRequest;
import lab.contracts.detector.model.Incident;
import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.control.evaluation.BolaAssessment;
import lab.control.evaluation.BolaEvaluator;
import lab.control.evaluation.CredentialStuffingEvaluator;
import lab.control.evaluation.CsAssessment;
import lab.control.evaluation.DetectionEvaluator.Analysis;
import lab.control.fixture.PreparedFixture;
import lab.control.fixture.ShopFixtureManager;
import lab.control.fixture.ShopTarget;
import lab.control.result.BolaAssessmentRepository;
import lab.control.result.StepResultRepository;
import lab.control.runner.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class TrialExecution {
    private static final Logger LOG = LoggerFactory.getLogger(TrialExecution.class);
    private static final Duration FINALIZATION_TIMEOUT = Duration.ofSeconds(30);
    private static final int DEFAULT_BENIGN_STEP_BUDGET = 120;
    private static final List<ShopTarget> TARGETS = List.of(ShopTarget.VULNERABLE, ShopTarget.PROTECTED);

    private final TrialRepository trials;
    private final StepResultRepository steps;
    private final ShopFixtureManager fixtures;
    private final ScenarioRunner runner;
    private final BenignUserScenario scenario;
    private final BenignSessionGenerator benignGenerator;
    private final AttackScenarios attacks;
    private final BolaEvaluator bolaEvaluator;
    private final BolaAssessmentRepository bolaAssessments;
    private final CredentialStuffingEvaluator csEvaluator;
    private final TrialEndpoints endpoints;
    private final Duration runTimeout;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("trial-execution").daemon(true).factory());
    private final Map<UUID, RunHandle> handles = new ConcurrentHashMap<>();

    TrialExecution(TrialRepository trials, StepResultRepository steps, ShopFixtureManager fixtures,
                   ScenarioRunner runner, BenignUserScenario scenario, BenignSessionGenerator benignGenerator,
                   AttackScenarios attacks, BolaEvaluator bolaEvaluator, BolaAssessmentRepository bolaAssessments,
                   CredentialStuffingEvaluator csEvaluator,
                   TrialEndpoints endpoints,
                   @Value("${lab.runner.run-timeout:PT5M}") Duration runTimeout) {
        this.trials = trials;
        this.steps = steps;
        this.fixtures = fixtures;
        this.runner = runner;
        this.scenario = scenario;
        this.benignGenerator = benignGenerator;
        this.attacks = attacks;
        this.bolaEvaluator = bolaEvaluator;
        this.bolaAssessments = bolaAssessments;
        this.csEvaluator = csEvaluator;
        this.endpoints = endpoints;
        this.runTimeout = runTimeout;
    }

    public void start(TrialSnapshot trial) {
        executor.execute(() -> execute(trial));
    }

    public void cancel(UUID trialId) {
        RunHandle handle = handles.get(trialId);
        if (handle != null) {
            handle.cancel();
        }
    }

    private void execute(TrialSnapshot trial) {
        List<FinishedRun> reports = new ArrayList<>(TARGETS.size());
        TrialState state = TrialState.COMPLETED;
        String error = null;
        boolean cleanupSafe = true;
        try {
            checkCancellation(trial.id());
            endpoints.requireCredentials();
            var fixture = fixtures.prepare(fixtures.generate(trial.seed(), trial.createdAt().toInstant()));
            var attackPlan = attacks.plan(trial.families(), fixture.manifest());
            long remainingSteps = RunContext.maxSteps() - attackPlan.plannedSteps();
            int benignBudget = (int) Math.min(remainingSteps, DEFAULT_BENIGN_STEP_BUDGET);
            if (benignBudget < BenignSessionGenerator.MIN_STEP_BUDGET) {
                throw new IllegalArgumentException("План прогона превышает бюджет шагов");
            }
            var sessions = benignGenerator.generate(fixture.manifest(), trial.families(), trial.seed(), benignBudget);
            long benignSteps = sessions.stream().mapToLong(session -> session.actions().size()).sum();
            if (benignSteps + attackPlan.plannedSteps() > RunContext.maxSteps()) {
                throw new IllegalArgumentException("План прогона превышает бюджет шагов");
            }
            long planned = (benignSteps + attackPlan.plannedSteps()) * TARGETS.size();
            long finished = 0;
            for (ShopTarget target : TARGETS) {
                checkCancellation(trial.id());
                var run = executeRun(trial, target, fixture, sessions, attackPlan, planned, finished);
                reports.add(run);
                finished += run.finished();
                trials.progress(trial.id(), TrialState.FINALIZING, planned, finished);
                cleanupSafe = run.cleanupSafe();
                if (run.state() != TrialState.COMPLETED) {
                    state = run.state();
                    error = run.error();
                    break;
                }
            }
        } catch (TrialCancelled cancelled) {
            state = TrialState.CANCELLED;
        } catch (TrialEndpoints.MissingCredentials failure) {
            state = TrialState.FAILED;
            error = failure.getMessage();
        } catch (RuntimeException failure) {
            LOG.error("Не удалось выполнить испытание {}", trial.id(), failure);
            state = TrialState.INCONCLUSIVE;
            error = "Не удалось выполнить испытание";
            cleanupSafe = false;
        }
        try {
            trials.finish(BenignTrialReport.trial(trial, state, reports), cleanupSafe, error);
        } catch (RuntimeException failure) {
            LOG.error("Не удалось сохранить результат испытания {}", trial.id(), failure);
            trials.markInterrupted(trial.id());
        }
    }

    private FinishedRun executeRun(TrialSnapshot trial, ShopTarget target, PreparedFixture fixture,
                                   List<BenignSession> sessions, AttackScenarios.Plan attackPlan,
                                   long planned, long finished) {
        UUID runId = UUID.randomUUID();
        var gateway = new RunRuntime(endpoints.gateway(runId));
        var shop = new RunRuntime(endpoints.shop(target, runId));
        var gatewayTarget = GatewayTarget.valueOf(target.name());
        var setup = new RunSetup(RunSetup.ModeEnum.valueOf(target.name()),
                utc(fixture.manifest().businessTimeBase()), utc(Instant.now().plus(runTimeout).plus(FINALIZATION_TIMEOUT)));
        var evidence = new AtomicReference<List<BenignUserScenario.SessionEvidence>>(List.of());
        var attackEvidence = new AtomicReference<>(AttackScenarios.planned(attackPlan));
        TrialState state = TrialState.COMPLETED;
        String error = null;
        UUID detectorInstance = null;
        boolean runnerStopped = true;
        try {
            trials.progress(trial.id(), TrialState.PREPARING, planned, finished);
            gateway.prepare(setup);
            shop.prepare(setup);
            checkCancellation(trial.id());
            fixtures.load(target, fixture);
            AnalysisStatus analysis = endpoints.prepareAnalysis(runId);
            if (analysis.getState() != AnalysisStatus.StateEnum.ACCEPTING) {
                throw new RunFailed("Detector не принял новый прогон");
            }
            detectorInstance = analysis.getInstanceId();
            checkCancellation(trial.id());
            shop.open();
            gateway.open();
            trials.progress(trial.id(), TrialState.RUNNING, planned, finished);
            RunResult result = run(trial.id(), runId, gatewayTarget, sessions, attackPlan, evidence, attackEvidence);
            if (result.outcome() == RunOutcome.CANCELLED || trials.cancellationRequested(trial.id())) {
                state = TrialState.CANCELLED;
            } else if (result.outcome() != RunOutcome.COMPLETED || result.startedSteps() != result.steps().size()) {
                state = TrialState.INCONCLUSIVE;
                error = "Выполнение прогона прервано";
            } else if (!successful(sessions, evidence.get())) {
                state = TrialState.FAILED;
                error = "Обычная сессия завершилась с ошибкой";
            }
        } catch (TrialCancelled cancelled) {
            state = TrialState.CANCELLED;
        } catch (RunnerNotStopped failure) {
            runnerStopped = false;
            state = TrialState.INCONCLUSIVE;
            error = failure.getMessage();
        } catch (TrialEndpoints.CallFailed | RunFailed failure) {
            state = TrialState.INCONCLUSIVE;
            error = failure.getMessage();
        } catch (RuntimeException failure) {
            LOG.error("Ошибка прогона {} испытания {}", runId, trial.id(), failure);
            state = TrialState.INCONCLUSIVE;
            error = "Ошибка подготовки или выполнения прогона";
        }

        try {
            trials.progress(trial.id(), TrialState.FINALIZING, planned, finished);
        } catch (RuntimeException failure) {
            LOG.error("Не удалось сохранить состояние прогона {}", runId, failure);
            state = TrialState.INCONCLUSIVE;
            error = "Не удалось сохранить состояние прогона";
        }
        var closeDeadline = Instant.now().plus(FINALIZATION_TIMEOUT);
        boolean cleanupSafe = runnerStopped;
        Analysis analysis = null;
        Integer gatewaySequence = null;
        Integer shopSequence = null;
        try {
            gatewaySequence = gateway.closeAndWait(closeDeadline);
        } catch (TrialEndpoints.CallFailed | RunFailed failure) {
            cleanupSafe = false;
            error = failure.getMessage();
        }
        try {
            shopSequence = shop.closeAndWait(closeDeadline);
        } catch (TrialEndpoints.CallFailed | RunFailed failure) {
            cleanupSafe = false;
            if (error == null) {
                error = failure.getMessage();
            }
        }
        if (!cleanupSafe) {
            state = TrialState.INCONCLUSIVE;
        }

        List<StepResult> saved = steps.findByRun(trial.id(), runId, gatewayTarget);
        var decisions = gateway.instanceId != null
                ? GatewayDecisionMapper.collect(endpoints, runId, gateway.instanceId, gatewaySequence, saved,
                        Instant.now().plus(FINALIZATION_TIMEOUT))
                : GatewayDecisionMapper.Snapshot.unavailable("Gateway не подтвердил закрытие прогона");
        if (!runnerStopped && decisions.complete()) {
            decisions = new GatewayDecisionMapper.Snapshot(decisions.byRequest(),
                    "Исполнитель не подтвердил завершение прогона");
        }
        if (!decisions.complete() && gateway.instanceId != null) {
            state = TrialState.INCONCLUSIVE;
            if (error == null) {
                error = decisions.error();
            }
        }
        if (detectorInstance != null && gatewaySequence != null && shopSequence != null) {
            try {
                analysis = finishAnalysis(runId, detectorInstance, gatewaySequence, shopSequence);
                if (!analysis.coversResponses(saved)) {
                    state = TrialState.INCONCLUSIVE;
                    if (error == null) {
                        error = "В Detector отсутствуют записи о завершённых HTTP-запросах";
                    }
                }
            } catch (TrialEndpoints.CallFailed | RunFailed failure) {
                state = TrialState.INCONCLUSIVE;
                if (error == null) {
                    error = failure.getMessage();
                }
            }
        }

        List<BolaAssessment> bola = List.of();
        if (attackPlan.bola() != null) {
            try {
                bola = bolaEvaluator.evaluate(trial.id(), runId, gatewayTarget, fixture.manifest().bola());
                bolaAssessments.save(trial.id(), runId, gatewayTarget, bola);
            } catch (RuntimeException failure) {
                LOG.error("Не удалось оценить или сохранить BOLA-кейсы прогона {}", runId, failure);
                state = TrialState.INCONCLUSIVE;
                error = error == null ? "Не удалось оценить или сохранить BOLA-кейсы" : error;
            }
        }

        List<CsAssessment> cs = List.of();
        if (attackPlan.credentialStuffing() != null) {
            try {
                cs = csEvaluator.assess(attackEvidence.get().validAttempts());
            } catch (RuntimeException failure) {
                LOG.error("Не удалось оценить CS-кейсы прогона {}", runId, failure);
                state = TrialState.INCONCLUSIVE;
                error = error == null ? "Не удалось оценить CS-кейсы" : error;
            }
        }

        return new FinishedRun(runId, target, state, evidence.get(), decisions, analysis, error, saved.size(), cleanupSafe,
                bola, cs, saved, attackEvidence.get());
    }

    private RunResult run(UUID trialId, UUID runId, GatewayTarget target, List<BenignSession> sessions,
                          AttackScenarios.Plan attackPlan,
                          AtomicReference<List<BenignUserScenario.SessionEvidence>> evidence,
                          AtomicReference<AttackScenarios.CredentialStuffingRun> attackEvidence) {
        checkCancellation(trialId);
        var handle = runner.start(trialId, runId, context -> {
            evidence.set(scenario.run(context, target, sessions));
            attackEvidence.set(attacks.run(context, target, attackPlan));
        });
        handles.put(trialId, handle);
        try {
            try {
                if (trials.cancellationRequested(trialId)) {
                    handle.cancel();
                }
            } catch (RuntimeException failure) {
                handle.cancel();
                throw new RunnerNotStopped("Не удалось проверить отмену прогона");
            }
            return handle.completion().toCompletableFuture()
                    .get(runTimeout.plus(FINALIZATION_TIMEOUT).toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            handle.cancel();
            Thread.currentThread().interrupt();
            throw new RunnerNotStopped("Ожидание исполнителя прервано");
        } catch (TimeoutException | ExecutionException failure) {
            handle.cancel();
            throw new RunnerNotStopped("Исполнитель не подтвердил завершение прогона");
        } finally {
            handles.remove(trialId, handle);
        }
    }

    private Analysis finishAnalysis(UUID runId, UUID instanceId, int gatewaySequence, int shopSequence) {
        Instant deadline = Instant.now().plus(FINALIZATION_TIMEOUT);
        AnalysisStatus status = endpoints.finishAnalysis(runId,
                new FinishAnalysisRequest(gatewaySequence, shopSequence, utc(deadline)));
        while (true) {
            if (!instanceId.equals(status.getInstanceId())) {
                throw new RunFailed("Detector перезапустился во время прогона");
            }
            if (status.getState() == AnalysisStatus.StateEnum.COMPLETED) {
                break;
            }
            if (status.getState() == AnalysisStatus.StateEnum.FAILED) {
                throw new RunFailed("Detector не завершил анализ");
            }
            pause(deadline, "Истёк срок завершения анализа Detector");
            status = endpoints.analysisStatus(runId);
        }

        Set<UUID> observed = status.getObservedRequestIds();
        if (observed == null) {
            throw new RunFailed("Detector не вернул идентификаторы запросов");
        }

        List<Incident> incidents = new ArrayList<>();
        Set<UUID> incidentIds = new HashSet<>();
        long total = -1;
        do {
            if (!Instant.now().isBefore(deadline)) {
                throw new RunFailed("Истёк срок чтения итоговых инцидентов");
            }
            var page = endpoints.incidents(runId, incidents.size());
            if (total < 0) {
                total = page.getTotal();
            }
            if (total > 10000 || total != page.getTotal() || incidents.size() + page.getItems().size() > total
                    || (page.getItems().isEmpty() && total > incidents.size())) {
                throw new RunFailed("Некорректная страница итоговых инцидентов");
            }
            for (Incident incident : page.getItems()) {
                if (!incidentIds.add(incident.getIncidentId())) {
                    throw new RunFailed("Detector вернул повторяющийся инцидент");
                }
                incidents.add(incident);
            }
        } while (incidents.size() < total);
        if (!instanceId.equals(endpoints.analysisStatus(runId).getInstanceId())) {
            throw new RunFailed("Detector перезапустился при чтении итоговых инцидентов");
        }
        return new Analysis(incidents, observed);
    }

    private void checkCancellation(UUID trialId) {
        if (trials.cancellationRequested(trialId)) {
            throw new TrialCancelled();
        }
    }

    private static boolean successful(List<BenignSession> sessions, List<BenignUserScenario.SessionEvidence> evidence) {
        return sessions.size() == evidence.size()
                && evidence.stream().allMatch(BenignUserScenario.SessionEvidence::isSuccessful);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static void pause(Instant deadline, String message) {
        Duration remaining = Duration.between(Instant.now(), deadline);
        if (remaining.isNegative() || remaining.isZero()) {
            throw new RunFailed(message);
        }
        try {
            Thread.sleep(Math.min(250, Math.max(1, remaining.toMillis())));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RunFailed("Ожидание завершения прогона прервано");
        }
    }

    @PreDestroy
    void stop() {
        handles.values().forEach(RunHandle::cancel);
        executor.shutdownNow();
        try {
            executor.awaitTermination(8, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class RunRuntime {
        private final TrialEndpoints.Runtime endpoint;
        private UUID instanceId;
        private boolean attempted;

        RunRuntime(TrialEndpoints.Runtime endpoint) {
            this.endpoint = endpoint;
        }

        void prepare(RunSetup setup) {
            attempted = true;
            RuntimeStatus reply;
            try {
                reply = endpoint.prepare(setup);
            } catch (TrialEndpoints.CallFailed failure) {
                attempted = failure.mayHaveReachedService();
                throw failure;
            }
            instanceId = reply.getInstanceId();
            requireState(reply, RuntimeStatus.StateEnum.PREPARED);
        }

        void open() {
            requireState(endpoint.open(), RuntimeStatus.StateEnum.OPEN);
        }

        int closeAndWait(Instant deadline) {
            if (!attempted) {
                return 0;
            }
            while (true) {
                TrialEndpoints.CloseReply close;
                try {
                    close = endpoint.closeRun();
                } catch (TrialEndpoints.CallFailed failure) {
                    if (!failure.responseTimedOut()) {
                        throw failure;
                    }
                    pause(deadline, failure.getMessage());
                    continue;
                }
                var status = close.status();
                if (instanceId == null) {
                    instanceId = status.getInstanceId();
                }
                if (!instanceId.equals(status.getInstanceId())) {
                    throw new RunFailed(endpoint.service() + " перезапустился во время прогона");
                }
                if (status.getState() == RuntimeStatus.StateEnum.CLOSED) {
                    return status.getLastSequence();
                }
                // HTTP 202 can accompany ERROR while admitted requests are still in flight.
                if (close.completed() || status.getState() != RuntimeStatus.StateEnum.ERROR) {
                    requireState(status, RuntimeStatus.StateEnum.CLOSING);
                }
                pause(deadline, runtimeError(status, endpoint.service() + " не подтвердил закрытие прогона"));
            }
        }

        private void requireState(RuntimeStatus status, RuntimeStatus.StateEnum expected) {
            if (!Objects.equals(instanceId, status.getInstanceId()) || status.getState() != expected) {
                throw new RunFailed(runtimeError(status, endpoint.service() + " не подтвердил состояние " + expected));
            }
        }

        private String runtimeError(RuntimeStatus status, String message) {
            if (status.getState() == RuntimeStatus.StateEnum.ERROR && status.getError() != null) {
                message += ", ERROR: " + status.getError();
            }
            return message.length() <= 500 ? message : message.substring(0, 500);
        }
    }

    record FinishedRun(UUID id, ShopTarget target, TrialState state,
                       List<BenignUserScenario.SessionEvidence> sessions, GatewayDecisionMapper.Snapshot decisions,
                       Analysis analysis, String error, int finished, boolean cleanupSafe,
                       List<BolaAssessment> bola, List<CsAssessment> cs,
                       List<StepResult> steps, AttackScenarios.CredentialStuffingRun csAttempts) {
    }

    private static final class TrialCancelled extends RuntimeException {
    }

    private static final class RunnerNotStopped extends RuntimeException {
        RunnerNotStopped(String message) {
            super(message);
        }
    }

    private static final class RunFailed extends RuntimeException {
        RunFailed(String message) {
            super(message);
        }
    }
}
