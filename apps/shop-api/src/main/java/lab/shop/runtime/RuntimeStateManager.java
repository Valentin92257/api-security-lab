package lab.shop.runtime;

import lab.shop.api.exception.ConflictException;
import lab.shop.api.exception.NotFoundException;
import lab.shop.application.BusinessClock;
import lab.shop.application.ShopImplementation;
import lab.shop.application.ShopMode;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/**
 * Потокобезопасное управление жизненным циклом прогона (Runtime API),
 * допуском бизнес-запросов и барьером завершения доставки access-логов.
 */
@Service
public class RuntimeStateManager {

    public static final int MAX_SEQUENCE = 100_000;
    private static final int MAX_ERROR_LENGTH = 500;

    private final UUID instanceId = UUID.randomUUID();
    private final ShopMode shopMode;
    private final RuntimeProperties properties;
    private final BusinessClock businessClock;
    private final List<RunLifecycleListener> runLifecycleListeners = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();
    private final Map<UUID, RunSession> sessions = new LinkedHashMap<>();
    private @Nullable RunSession activeSession;
    private int preRunInFlight;

    public RuntimeStateManager(ShopImplementation shopImplementation,
                               RuntimeProperties properties,
                               BusinessClock businessClock) {
        this.shopMode = Objects.requireNonNull(shopImplementation, "shopImplementation не может быть null").mode();
        this.properties = Objects.requireNonNull(properties, "properties не может быть null");
        this.businessClock = Objects.requireNonNull(businessClock, "businessClock не может быть null");
    }

    /**
     * Регистрирует слушателя жизненного цикла прогона. Вызывается компонентами,
     * которым нужно сбросить состояние при создании нового run.
     */
    public void addRunLifecycleListener(RunLifecycleListener listener) {
        runLifecycleListeners.add(Objects.requireNonNull(listener, "listener не может быть null"));
    }

    public UUID instanceId() {
        return instanceId;
    }

    public PrepareResult prepare(UUID runId, RunContext context) {
        Objects.requireNonNull(runId, "runId не может быть null");
        Objects.requireNonNull(context, "context не может быть null");

        if (context.mode() != shopMode) {
            throw new ConflictException("Режим прогона не совпадает с активным профилем магазина");
        }

        synchronized (lock) {
            RunSession existing = sessions.get(runId);
            if (existing != null) {
                if (!existing.matchesContext(context)) {
                    throw new ConflictException("Прогон уже подготовлен с другими параметрами");
                }
                return new PrepareResult(existing.toSnapshot(instanceId), false);
            }
            if (preRunInFlight > 0) {
                throw new ConflictException("Есть незавершённые запросы до подготовки прогона");
            }
            if (activeSession != null && activeSession.isActive()) {
                throw new ConflictException("Другой прогон ещё активен");
            }
            RunSession created = new RunSession(runId, context);
            sessions.put(runId, created);
            activeSession = created;
            businessClock.setBase(context.businessTimeBase());
            onRunPreparedLocked(runId);
            return new PrepareResult(created.toSnapshot(instanceId), true);
        }
    }

    public StatusSnapshot getStatus(UUID runId) {
        Objects.requireNonNull(runId, "runId не может быть null");
        synchronized (lock) {
            return requireSessionLocked(runId).toSnapshot(instanceId);
        }
    }

    public StatusSnapshot open(UUID runId) {
        Objects.requireNonNull(runId, "runId не может быть null");
        synchronized (lock) {
            RunSession session = requireSessionLocked(runId);
            if (session.state == State.PREPARED) {
                session.state = State.OPEN;
                return session.toSnapshot(instanceId);
            } else if (session.state == State.OPEN) {
                return session.toSnapshot(instanceId);
            }
            throw new ConflictException("Закрытый или аварийный прогон нельзя открыть повторно");
        }
    }

    public CloseResult close(UUID runId) {
        Objects.requireNonNull(runId, "runId не может быть null");
        long deadlineNanos = System.nanoTime() + properties.closeWaitTimeout().toNanos();
        synchronized (lock) {
            RunSession session = requireSessionLocked(runId);
            if (session.state == State.PREPARED || session.state == State.OPEN) {
                session.state = State.CLOSING;
                maybeFinishClosingLocked(session);
            }
            while (session.state == State.CLOSING || session.inFlight > 0) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    break;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(lock, remainingNanos);
                } catch (InterruptedException _) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            boolean finished = session.state != State.CLOSING && session.inFlight == 0;
            return new CloseResult(session.toSnapshot(instanceId), finished);
        }
    }

    public Admission tryBeginRequest() {
        synchronized (lock) {
            if (activeSession == null) {
                if (properties.requireOpenRun()) {
                    return Admission.rejected();
                }
                ++preRunInFlight;
                return Admission.passWithoutRun();
            } else if (activeSession.state == State.OPEN) {
                ++activeSession.inFlight;
                return Admission.admitted(activeSession);
            }
            return Admission.rejected();
        }
    }

    /**
     * Завершает ранее принятый запрос: для активного прогона выделяет {@code sequence},
     * передаёт его в {@code publishAccessLog}, фиксирует возможную локальную ошибку и уменьшает {@code inFlight}.
     */
    public void finishRequest(Admission admission, IntConsumer publishAccessLog) {
        Objects.requireNonNull(admission, "admission не может быть null");
        Objects.requireNonNull(publishAccessLog, "publishAccessLog не может быть null");

        if (admission.decision() == AdmissionDecision.REJECTED) {
            return;
        }
        if (admission.decision() == AdmissionDecision.PASS_WITHOUT_RUN) {
            synchronized (lock) {
                if (preRunInFlight > 0) {
                    --preRunInFlight;
                }
                if (preRunInFlight == 0) {
                    lock.notifyAll();
                }
            }
            return;
        }

        RunSession session = Objects.requireNonNull(admission.session(), "Для ADMITTED ожидалась сессия прогона");
        try {
            int sequence = allocateSequence(session);
            if (sequence > 0) {
                publishAccessLog.accept(sequence);
            }
        } catch (RuntimeException ex) {
            onLogError(session.runId(),
                    "Не удалось сформировать итоговую запись AccessLog: " + ex.getClass().getSimpleName());
        } finally {
            endRequest(session);
        }
    }

    public void onLogDelivered(UUID runId, int count) {
        Objects.requireNonNull(runId, "runId не может быть null");
        if (count <= 0) {
            return;
        }
        synchronized (lock) {
            RunSession session = sessions.get(runId);
            if (session == null) {
                return;
            }
            session.deliveredCount += count;
            maybeFinishClosingLocked(session);
        }
    }

    public void onLogError(UUID runId, String safeReason) {
        Objects.requireNonNull(runId, "runId не может быть null");
        synchronized (lock) {
            RunSession session = sessions.get(runId);
            if (session != null) {
                markErrorLocked(session, safeReason);
            }
        }
    }

    private void onRunPreparedLocked(UUID runId) {
        runLifecycleListeners.forEach(listener -> listener.onRunPrepared(runId));
    }

    private int allocateSequence(RunSession session) {
        synchronized (lock) {
            if (session.state == State.ERROR) {
                return -1;
            } else if (session.lastSequence >= MAX_SEQUENCE) {
                markErrorLocked(session, "Превышен лимит 100000 access-записей на прогон");
                return -1;
            }
            return ++session.lastSequence;
        }
    }

    private void endRequest(RunSession session) {
        synchronized (lock) {
            if (session.inFlight > 0) {
                --session.inFlight;
            }
            maybeFinishClosingLocked(session);
            if (session.inFlight == 0) {
                lock.notifyAll();
            }
        }
    }

    private RunSession requireSessionLocked(UUID runId) {
        RunSession session = sessions.get(runId);
        if (session == null) {
            throw new NotFoundException("Прогон не найден");
        }
        return session;
    }

    private void maybeFinishClosingLocked(RunSession session) {
        if (session.state == State.CLOSING
                && session.inFlight == 0
                && session.deliveredCount >= session.lastSequence) {
            session.state = State.CLOSED;
            lock.notifyAll();
        }
    }

    private void markErrorLocked(RunSession session, String safeReason) {
        if (session.state != State.ERROR && session.state != State.CLOSED) {
            session.state = State.ERROR;
            session.error = sanitizeError(safeReason);
            lock.notifyAll();
        }
    }

    private static String sanitizeError(@Nullable String reason) {
        if (reason == null || reason.isBlank()) {
            return "Ошибка обработки прогона";
        }
        return reason.length() <= MAX_ERROR_LENGTH ? reason : reason.substring(0, MAX_ERROR_LENGTH);
    }

    public enum State {
        PREPARED,
        OPEN,
        CLOSING,
        CLOSED,
        ERROR
    }

    public record RunContext(ShopMode mode, Instant businessTimeBase, Instant deadlineAt) {

        public RunContext {
            Objects.requireNonNull(mode, "mode не может быть null");
            Objects.requireNonNull(businessTimeBase, "businessTimeBase не может быть null");
            Objects.requireNonNull(deadlineAt, "deadlineAt не может быть null");
        }
    }

    public record StatusSnapshot(UUID instanceId, State state, int lastSequence, @Nullable String error) {
    }

    public record PrepareResult(StatusSnapshot status, boolean created) {
    }

    public record CloseResult(StatusSnapshot status, boolean completed) {
    }

    public enum AdmissionDecision {
        ADMITTED,
        PASS_WITHOUT_RUN,
        REJECTED
    }

    public record Admission(AdmissionDecision decision, @Nullable RunSession session) {

        static Admission admitted(RunSession session) {
            return new Admission(AdmissionDecision.ADMITTED, session);
        }

        static Admission passWithoutRun() {
            return new Admission(AdmissionDecision.PASS_WITHOUT_RUN, null);
        }

        static Admission rejected() {
            return new Admission(AdmissionDecision.REJECTED, null);
        }
    }

    public static final class RunSession {

        private final UUID runId;
        private final RunContext context;
        private State state = State.PREPARED;
        private int inFlight;
        private int lastSequence;
        private int deliveredCount;
        private @Nullable String error;

        private RunSession(UUID runId, RunContext context) {
            this.runId = runId;
            this.context = context;
        }

        public UUID runId() {
            return runId;
        }

        private boolean matchesContext(RunContext other) {
            return context.equals(other);
        }

        private boolean isActive() {
            return state == State.PREPARED
                    || state == State.OPEN
                    || state == State.CLOSING
                    || inFlight > 0;
        }

        private StatusSnapshot toSnapshot(UUID instanceId) {
            return new StatusSnapshot(instanceId, state, lastSequence, error);
        }
    }
}
