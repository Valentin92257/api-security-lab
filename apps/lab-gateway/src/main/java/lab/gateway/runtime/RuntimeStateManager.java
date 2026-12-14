package lab.gateway.runtime;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

import lab.contracts.runtime.model.GatewayDecision;
import lab.contracts.runtime.model.GatewayDecisionPage;
import lab.gateway.http.ShopRoute;
import org.springframework.stereotype.Service;

@Service
public class RuntimeStateManager {
    public static final int MAX_SEQUENCE = 100_000;
    private static final int MAX_DECISIONS = 10_000;
    private static final int MAX_ERROR_LENGTH = 500;

    private final UUID instanceId = UUID.randomUUID();
    private final GatewayRuntimeProperties properties;
    private final Object lock = new Object();
    private final Map<UUID, RunSession> sessions = new HashMap<>();
    private RunSession active;
    // Only the latest run retains its snapshot. The next prepare follows report collection.
    private final Map<UUID, GatewayDecision> decisions = new LinkedHashMap<>();
    private boolean decisionsComplete;
    private int inFlightWithoutRun;

    public RuntimeStateManager(GatewayRuntimeProperties properties) {
        this.properties = properties;
    }

    public UUID instanceId() {
        return instanceId;
    }

    public PrepareResult prepare(UUID runId, RunContext context) {
        Objects.requireNonNull(runId);
        Objects.requireNonNull(context);
        synchronized (lock) {
            RunSession existing = sessions.get(runId);
            if (existing != null) {
                if (!existing.context.equals(context)) {
                    throw new RuntimeConflictException("Run is already prepared with other parameters");
                }
                return new PrepareResult(existing.snapshot(instanceId), false);
            }
            if (active != null && active.isActive()) {
                throw new RuntimeConflictException("Another run is still active");
            }
            if (inFlightWithoutRun > 0) {
                throw new RuntimeConflictException("Requests admitted without a run are still in flight");
            }
            RunSession created = new RunSession(runId, context);
            sessions.put(runId, created);
            active = created;
            decisions.clear();
            decisionsComplete = true;
            return new PrepareResult(created.snapshot(instanceId), true);
        }
    }

    public Snapshot status(UUID runId) {
        synchronized (lock) {
            return require(runId).snapshot(instanceId);
        }
    }

    public Snapshot open(UUID runId) {
        synchronized (lock) {
            RunSession session = require(runId);
            if (session.state == State.PREPARED) {
                session.state = State.OPEN;
            } else if (session.state != State.OPEN) {
                throw new RuntimeConflictException("A closed or failed run cannot be opened");
            }
            return session.snapshot(instanceId);
        }
    }

    public CloseResult close(UUID runId) {
        long deadline = System.nanoTime() + properties.closeWaitTimeout().toNanos();
        synchronized (lock) {
            RunSession session = require(runId);
            if (session.state == State.PREPARED || session.state == State.OPEN) {
                session.state = State.CLOSING;
                finishClosingIfDone(session);
            }
            while (session.state == State.CLOSING || (session.state == State.ERROR && session.inFlight > 0)) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(lock, remaining);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return new CloseResult(session.snapshot(instanceId), session.state != State.CLOSING);
        }
    }

    public Admission tryBegin(ShopRoute route) {
        synchronized (lock) {
            if (active == null || !active.isActive()) {
                if (properties.requireOpenRun()) {
                    return Admission.rejected(AdmissionDecision.RUN_NOT_OPEN);
                }
                inFlightWithoutRun++;
                return new Admission(AdmissionDecision.WITHOUT_RUN, null);
            }
            if (active.state != State.OPEN) {
                return Admission.rejected(AdmissionDecision.RUN_NOT_OPEN);
            }
            if (active.context.mode() != route) {
                return Admission.rejected(AdmissionDecision.ROUTE_NOT_IN_RUN);
            }
            active.inFlight++;
            return new Admission(AdmissionDecision.ADMITTED, active);
        }
    }

    public GatewayDecisionPage decisions(UUID runId, int limit, int offset) {
        synchronized (lock) {
            RunSession session = require(runId);
            if (session != active) {
                throw new RunNotFoundException();
            }
            if (session.state != State.CLOSED && !(session.state == State.ERROR && session.inFlight == 0)) {
                throw new RuntimeConflictException("Gateway decisions are not final");
            }
            return new GatewayDecisionPage(instanceId, offset, decisions.size(), decisionsComplete,
                    decisions.values().stream().skip(offset).limit(limit).toList());
        }
    }

    public void finish(Admission admission, GatewayDecision decision, IntConsumer publisher) {
        if (admission.decision() == AdmissionDecision.WITHOUT_RUN) {
            synchronized (lock) {
                inFlightWithoutRun = Math.max(0, inFlightWithoutRun - 1);
            }
            return;
        }
        RunSession session = admission.session();
        if (session == null) {
            return;
        }
        try {
            int sequence = recordRequest(session, decision);
            if (sequence > 0) {
                publisher.accept(sequence);
            }
        } catch (RuntimeException failure) {
            failed(session.runId, "Access log record was not created: " + failure.getClass().getSimpleName());
        } finally {
            synchronized (lock) {
                session.inFlight = Math.max(0, session.inFlight - 1);
                finishClosingIfDone(session);
            }
        }
    }

    public void delivered(UUID runId, int count) {
        synchronized (lock) {
            RunSession session = sessions.get(runId);
            if (session != null && count > 0) {
                session.delivered += count;
                finishClosingIfDone(session);
            }
        }
    }

    public void failed(UUID runId, String safeReason) {
        synchronized (lock) {
            RunSession session = sessions.get(runId);
            if (session != null && session.state != State.ERROR && session.state != State.CLOSED) {
                session.state = State.ERROR;
                String reason = safeReason == null || safeReason.isBlank() ? "Run processing failed" : safeReason;
                session.error = reason.length() <= MAX_ERROR_LENGTH ? reason : reason.substring(0, MAX_ERROR_LENGTH);
                lock.notifyAll();
            }
        }
    }

    private int recordRequest(RunSession session, GatewayDecision decision) {
        synchronized (lock) {
            // A failed log delivery must not discard decisions of already admitted requests.
            UUID id = decision.getRequestId();
            if (decisions.containsKey(id)) {
                decisions.put(id, new GatewayDecision(id, GatewayDecision.DecisionEnum.UNKNOWN));
                decisionsComplete = false;
            } else if (decisions.size() == MAX_DECISIONS) {
                decisionsComplete = false;
            } else {
                decisions.put(id, decision);
            }
            if (session.state == State.ERROR) {
                return 0;
            }
            if (session.lastSequence >= MAX_SEQUENCE) {
                failed(session.runId, "Access log limit of 100000 records per run exceeded");
                return 0;
            }
            return ++session.lastSequence;
        }
    }

    private void finishClosingIfDone(RunSession session) {
        if (session.state == State.ERROR && session.inFlight == 0) {
            lock.notifyAll();
            return;
        }
        if (session.state == State.CLOSING && session.inFlight == 0 && session.delivered >= session.lastSequence) {
            session.state = State.CLOSED;
            lock.notifyAll();
        }
    }

    private RunSession require(UUID runId) {
        RunSession session = sessions.get(runId);
        if (session == null) {
            throw new RunNotFoundException();
        }
        return session;
    }

    public enum State { PREPARED, OPEN, CLOSING, CLOSED, ERROR }

    public enum AdmissionDecision { ADMITTED, WITHOUT_RUN, RUN_NOT_OPEN, ROUTE_NOT_IN_RUN }

    public record RunContext(ShopRoute mode, Instant businessTimeBase, Instant deadlineAt) {
        public RunContext {
            Objects.requireNonNull(mode);
            Objects.requireNonNull(businessTimeBase);
            Objects.requireNonNull(deadlineAt);
        }
    }

    public record Snapshot(UUID instanceId, State state, int lastSequence, String error) {
    }

    public record PrepareResult(Snapshot status, boolean created) {
    }

    public record CloseResult(Snapshot status, boolean completed) {
    }

    public record Admission(AdmissionDecision decision, RunSession session) {
        static Admission rejected(AdmissionDecision decision) {
            return new Admission(decision, null);
        }

        public boolean accepted() {
            return decision == AdmissionDecision.ADMITTED || decision == AdmissionDecision.WITHOUT_RUN;
        }

        public UUID runId() {
            return session == null ? null : session.runId;
        }
    }

    public static final class RunSession {
        private final UUID runId;
        private final RunContext context;
        private State state = State.PREPARED;
        private int inFlight;
        private int lastSequence;
        private int delivered;
        private String error;

        private RunSession(UUID runId, RunContext context) {
            this.runId = runId;
            this.context = context;
        }

        private boolean isActive() {
            return state == State.PREPARED || state == State.OPEN || state == State.CLOSING || inFlight > 0;
        }

        private Snapshot snapshot(UUID instanceId) {
            return new Snapshot(instanceId, state, lastSequence, error);
        }
    }
}
