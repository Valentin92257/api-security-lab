package lab.control.trial;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import lab.contracts.control.model.RunProgress;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.json.ContractValidationException;
import lab.control.result.StepResultRepository;
import lab.control.result.StepResultRepository.StepPage;
import lab.control.runner.GatewayTarget;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TrialService {
    private final TrialRepository repository;
    private final TrialExecution execution;
    private final AttackScenarios attacks;
    private final StepResultRepository steps;

    public TrialService(TrialRepository repository, TrialExecution execution, AttackScenarios attacks,
                        StepResultRepository steps) {
        this.repository = repository;
        this.execution = execution;
        this.attacks = attacks;
        this.steps = steps;
    }

    @Transactional
    public StartResult create(UUID key, List<String> families, Integer requestedSeed, String requestedName,
                              OffsetDateTime requestedBusinessTimeBase) {
        List<String> normalizedFamilies = families.stream().sorted().toList();
        OffsetDateTime base = normalize(requestedBusinessTimeBase);
        var active = repository.lockSlot();
        var previous = repository.findRequest(key);
        if (previous.isPresent()) {
            var request = previous.get();
            if (!request.families().equals(normalizedFamilies)
                    || !Objects.equals(request.requestedSeed(), requestedSeed)
                    || !Objects.equals(request.requestedName(), requestedName)
                    || !sameInstant(request.requestedBusinessTimeBase(), base)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key уже использован с другим запросом");
            }
            return new StartResult(request, true);
        }
        if (!attacks.supportedFamilies().containsAll(normalizedFamilies)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Выбрано неподдерживаемое семейство атак");
        }
        if (active.isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Слот предыдущего эксперимента ещё занят");
        }
        int seed = requestedSeed != null ? requestedSeed : ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE);
        var trial = repository.insert(UUID.randomUUID(), normalizedFamilies, seed, key, requestedSeed,
                requestedName, base);
        afterCommit(() -> execution.start(trial));
        return new StartResult(trial, false);
    }

    private static OffsetDateTime normalize(OffsetDateTime value) {
        return value == null ? null : value.toInstant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
    }

    private static boolean sameInstant(OffsetDateTime left, OffsetDateTime right) {
        return left == null ? right == null : right != null && left.isEqual(right);
    }

    @Transactional(readOnly = true)
    public TrialSnapshot get(UUID id) {
        return repository.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Эксперимент не найден"));
    }

    @Transactional(readOnly = true)
    public TrialDetail detail(UUID id) {
        TrialSnapshot trial = get(id);
        List<RunProgress> runs = switch (TrialState.valueOf(trial.state())) {
            case PREPARING, RUNNING, FINALIZING -> List.of();
            case COMPLETED, CANCELLED, FAILED, INCONCLUSIVE -> readableReport(id)
                    .map(report -> reportProgress(trial, report))
                    .orElseGet(List::of);
        };
        return new TrialDetail(trial, runs);
    }

    private Optional<TrialReport> readableReport(UUID id) {
        try {
            return repository.findReport(id);
        } catch (ContractValidationException outdated) {
            return Optional.empty();
        }
    }

    private List<RunProgress> reportProgress(TrialSnapshot trial, TrialReport report) {
        Map<UUID, Long> finishedByRun = steps.countByRun(trial.id());
        // The ordinary plan is identical for both modes. Archived trials store its combined size.
        long plannedPerMode = trial.plannedSteps() % 2 == 0 ? trial.plannedSteps() / 2 : 0;
        return List.of(RunProgress.ModeEnum.VULNERABLE, RunProgress.ModeEnum.PROTECTED).stream()
                .map(mode -> {
                    var run = report.getRuns().stream().filter(item -> item.getMode().name().equals(mode.name()))
                            .findFirst().orElse(null);
                    if (run == null) {
                        return new RunProgress(null, mode, RunProgress.StateEnum.PENDING, plannedPerMode, 0L);
                    }
                    long finished = finishedByRun.getOrDefault(run.getRunId(), 0L);
                    long planned = run.getState() == RunReport.StateEnum.COMPLETED ? finished : plannedPerMode;
                    return new RunProgress(run.getRunId(), mode, RunProgress.StateEnum.valueOf(run.getState().name()),
                            planned, finished);
                }).toList();
    }

    @Transactional(readOnly = true)
    public TrialList list(int limit, int offset) {
        return new TrialList(repository.list(limit, offset), repository.count());
    }

    public Set<String> scenarios() {
        return attacks.supportedFamilies();
    }

    @Transactional
    public TrialSnapshot cancel(UUID id) {
        if (repository.requestCancellation(id)) {
            afterCommit(() -> execution.cancel(id));
        }
        return get(id);
    }

    @Transactional(readOnly = true)
    public TrialReport report(UUID id) {
        get(id);
        return repository.findReport(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Отчёт ещё не сформирован"));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StepPage steps(UUID id, GatewayTarget target, Set<UUID> requestIds, int limit, int offset) {
        get(id);
        return steps.findByTrial(id, target, requestIds, limit, offset);
    }

    private static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    @Transactional
    public void recoverInterrupted() {
        repository.lockSlot().ifPresent(repository::markInterrupted);
    }

    public record StartResult(TrialSnapshot trial, boolean replayed) {
    }

    public record TrialDetail(TrialSnapshot trial, List<RunProgress> runs) {
    }

    public record TrialList(List<TrialSnapshot> items, long total) {
    }
}
