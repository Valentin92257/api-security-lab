package lab.control.runner;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class RunContext {
    static final int MAX_STEPS = 400;
    static final int MAX_CONCURRENT_STEPS = 4;

    public static int maxSteps() {
        return MAX_STEPS;
    }

    public static int maxConcurrentSteps() {
        return MAX_CONCURRENT_STEPS;
    }

    private final UUID trialId;
    private final UUID runId;
    private final long deadline;
    private final List<StepResult> steps = new ArrayList<>();
    private RunOutcome outcome;
    private CompletableFuture<?> pending;
    private CompletableFuture<Void> drained;
    private final List<CompletableFuture<?>> groupPending = new ArrayList<>();
    private CompletableFuture<Void> groupDrained;
    private int startedSteps;
    private boolean finishing;
    private boolean finished;

    public RunContext(UUID trialId, UUID runId, Duration timeout) {
        this.trialId = Objects.requireNonNull(trialId);
        this.runId = Objects.requireNonNull(runId);
        Objects.requireNonNull(timeout);
        long nanos;
        try {
            nanos = timeout.toNanos();
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("Run timeout is too large");
        }
        if (nanos <= 0) {
            throw new IllegalArgumentException("Run timeout must be positive");
        }
        deadline = System.nanoTime() + nanos;
    }

    public UUID trialId() {
        return trialId;
    }

    public UUID runId() {
        return runId;
    }

    long remainingNanos() {
        return Math.max(0, deadline - System.nanoTime());
    }

    public boolean isStopped() {
        if (remainingNanos() == 0) {
            timeout();
        }
        if (Thread.currentThread().isInterrupted()) {
            cancel();
        }
        synchronized (this) {
            return outcome != null || finishing || finished;
        }
    }

    synchronized <T> CompletableFuture<T> dispatch(Supplier<CompletableFuture<T>> send) {
        if (isStopped()) {
            throw new CancellationException("Run is stopped");
        }
        if (pending != null || !groupPending.isEmpty()) {
            throw new IllegalStateException("A step is already running");
        }
        if (startedSteps == MAX_STEPS) {
            fail();
            throw new IllegalStateException("Run step budget exceeded");
        }
        startedSteps++;
        CompletableFuture<T> future;
        try {
            future = Objects.requireNonNull(send.get());
        } catch (RuntimeException | Error error) {
            fail();
            throw error;
        }
        pending = future;
        drained = new CompletableFuture<>();
        return future;
    }

    /**
     * Параллельная группа одновременных отправок с общими deadline, отменой и бюджетом прогона.
     * Все участники группы считаются обычными шагами и ждут завершения каждого в {@link #finish()}.
     */
    synchronized <T> List<CompletableFuture<T>> dispatchGroup(List<Supplier<CompletableFuture<T>>> sends) {
        if (isStopped()) {
            throw new CancellationException("Run is stopped");
        }
        if (pending != null || !groupPending.isEmpty()) {
            throw new IllegalStateException("A step is already running");
        }
        if (sends == null || sends.isEmpty() || sends.size() > MAX_CONCURRENT_STEPS) {
            fail();
            throw new IllegalArgumentException("Invalid step group size");
        }
        if (startedSteps + sends.size() > MAX_STEPS) {
            fail();
            throw new IllegalStateException("Run step budget exceeded");
        }
        startedSteps += sends.size();
        List<CompletableFuture<T>> futures;
        try {
            futures = new ArrayList<>(sends.size());
            for (Supplier<CompletableFuture<T>> send : sends) {
                futures.add(Objects.requireNonNull(send.get()));
            }
        } catch (RuntimeException | Error error) {
            fail();
            throw error;
        }
        groupPending.addAll(futures);
        groupDrained = new CompletableFuture<>();
        return futures;
    }

    void release(CompletableFuture<?> future) {
        CompletableFuture<Void> completed;
        synchronized (this) {
            if (pending == future) {
                pending = null;
                completed = drained;
                drained = null;
            } else if (groupPending.remove(future)) {
                if (groupPending.isEmpty()) {
                    completed = groupDrained;
                    groupDrained = null;
                } else {
                    return;
                }
            } else {
                throw new IllegalStateException("Step does not belong to this run");
            }
        }
        if (completed != null) {
            completed.complete(null);
        }
    }

    synchronized void record(StepResult result) {
        if (finished || steps.size() == MAX_STEPS) {
            throw new IllegalStateException("Run cannot accept more results");
        }
        steps.add(result);
    }

    boolean cancel() {
        return stop(RunOutcome.CANCELLED);
    }

    boolean timeout() {
        return stop(RunOutcome.TIMED_OUT);
    }

    void fail() {
        stop(RunOutcome.FAILED);
    }

    private boolean stop(RunOutcome reason) {
        List<CompletableFuture<?>> requests;
        synchronized (this) {
            if (finished || outcome != null && reason != RunOutcome.FAILED) {
                return false;
            }
            outcome = reason;
            requests = new ArrayList<>(groupPending.size() + 1);
            if (pending != null) {
                requests.add(pending);
            }
            requests.addAll(groupPending);
        }
        for (CompletableFuture<?> request : requests) {
            request.cancel(true);
        }
        return true;
    }

    synchronized boolean timedOut() {
        return outcome == RunOutcome.TIMED_OUT;
    }

    RunResult finish() {
        isStopped();
        CompletableFuture<Void> remaining;
        synchronized (this) {
            finishing = true;
            remaining = drained != null ? drained : null;
        }
        if (remaining != null) {
            remaining.join();
        }
        CompletableFuture<Void> groupRemaining;
        synchronized (this) {
            groupRemaining = groupDrained;
        }
        if (groupRemaining != null) {
            groupRemaining.join();
        }
        isStopped();
        synchronized (this) {
            if (startedSteps != steps.size()) {
                outcome = RunOutcome.FAILED;
            }
            finished = true;
            return new RunResult(trialId, runId, outcome == null ? RunOutcome.COMPLETED : outcome,
                    startedSteps, steps);
        }
    }
}
