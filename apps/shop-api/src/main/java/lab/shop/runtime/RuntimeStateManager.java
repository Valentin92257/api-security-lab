package lab.shop.runtime;

import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.shop.api.exception.ConflictException;
import lab.shop.api.exception.NotFoundException;
import lab.shop.application.BusinessClock;
import lab.shop.application.ShopImplementation;
import lab.shop.application.ShopMode;
import lab.shop.logging.DetectorLogShipper;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Потокобезопасное управление жизненным циклом прогона (Runtime API),
 * допуском бизнес-запросов и барьером завершения доставки access-логов в Detector.
 */
@Service
public class RuntimeStateManager {

    public static final int MAX_SEQUENCE = 100_000;
    private static final int MAX_ERROR_LENGTH = 500;

    private final UUID instanceId = UUID.randomUUID();
    private final ShopMode shopMode;
    private final RuntimeProperties properties;
    private final BusinessClock businessClock;
    private final Object lock = new Object();
    private final Map<UUID, RunSession> sessions;
    private final DetectorLogShipper.DeliveryListener deliveryListener;
    private @Nullable RunSession activeSession;

    public RuntimeStateManager(ShopImplementation shopImplementation,
                               RuntimeProperties properties,
                               BusinessClock businessClock) {
        this.shopMode = Objects.requireNonNull(shopImplementation, "shopImplementation не может быть null").mode();
        this.properties = Objects.requireNonNull(properties, "properties не может быть null");
        this.businessClock = Objects.requireNonNull(businessClock, "businessClock не может быть null");
        this.sessions = new LinkedHashMap<>();
        this.deliveryListener = new DetectorLogShipper.DeliveryListener() {
            @Override
            public void onDelivered(UUID runId, int count) {
                RuntimeStateManager.this.onDelivered(runId, count);
            }

            @Override
            public void onError(UUID runId, String safeReason) {
                RuntimeStateManager.this.markError(runId, safeReason);
            }
        };
    }

    public UUID instanceId() {
        return instanceId;
    }

    public DetectorLogShipper.DeliveryListener deliveryListener() {
        return deliveryListener;
    }

    public PrepareResult prepare(UUID runId, RunSetup setup) {
        Objects.requireNonNull(runId, "runId не может быть null");
        Objects.requireNonNull(setup, "setup не может быть null");

        if (!modeMatchesProfile(setup.getMode())) {
            throw new ConflictException("Режим прогона не совпадает с активным профилем магазина");
        }

        synchronized (lock) {
            RunSession existing = sessions.get(runId);
            if (existing != null) {
                if (!existing.matchesSetup(setup)) {
                    throw new ConflictException("Прогон уже подготовлен с другими параметрами");
                }
                return new PrepareResult(existing.toStatus(instanceId), false);
            }
            if (activeSession != null && activeSession.isActive()) {
                throw new ConflictException("Другой прогон ещё активен");
            }
            RunSession created = new RunSession(runId, setup);
            sessions.put(runId, created);
            activeSession = created;
            businessClock.setBase(setup.getBusinessTimeBase().toInstant());
            return new PrepareResult(created.toStatus(instanceId), true);
        }
    }

    public RuntimeStatus getStatus(UUID runId) {
        Objects.requireNonNull(runId, "runId не может быть null");
        synchronized (lock) {
            return requireSessionLocked(runId).toStatus(instanceId);
        }
    }

    public RuntimeStatus open(UUID runId) {
        Objects.requireNonNull(runId, "runId не может быть null");
        synchronized (lock) {
            RunSession session = requireSessionLocked(runId);
            if (session.state == RuntimeStatus.StateEnum.PREPARED) {
                session.state = RuntimeStatus.StateEnum.OPEN;
                return session.toStatus(instanceId);
            } else if (session.state == RuntimeStatus.StateEnum.OPEN) {
                return session.toStatus(instanceId);
            }
            throw new ConflictException("Закрытый или аварийный прогон нельзя открыть повторно");
        }
    }

    public CloseResult close(UUID runId) {
        Objects.requireNonNull(runId, "runId не может быть null");
        long deadlineNanos = System.nanoTime() + properties.closeWaitTimeout().toNanos();
        synchronized (lock) {
            RunSession session = requireSessionLocked(runId);
            if (session.state == RuntimeStatus.StateEnum.PREPARED || session.state == RuntimeStatus.StateEnum.OPEN) {
                session.state = RuntimeStatus.StateEnum.CLOSING;
                maybeFinishClosingLocked(session);
            }
            while (session.state == RuntimeStatus.StateEnum.CLOSING || session.inFlight > 0) {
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
            boolean finished = session.state != RuntimeStatus.StateEnum.CLOSING && session.inFlight == 0;
            return new CloseResult(session.toStatus(instanceId), finished);
        }
    }

    public Admission tryBeginRequest() {
        synchronized (lock) {
            if (activeSession == null) {
                return properties.requireOpenRun() ? Admission.rejected() : Admission.passWithoutRun();
            } else if (activeSession.state == RuntimeStatus.StateEnum.OPEN) {
                ++activeSession.inFlight;
                return Admission.admitted(activeSession);
            }
            return Admission.rejected();
        }
    }

    /**
     * Выделяет очередной порядковый номер записи (1..100000) для прогона.
     * Возвращает {@code -1}, если прогон уже перешёл в {@code ERROR} или превышен лимит.
     */
    public int allocateSequence(RunSession session) {
        Objects.requireNonNull(session, "session не может быть null");
        synchronized (lock) {
            if (session.state == RuntimeStatus.StateEnum.ERROR) {
                return -1;
            } else if (session.lastSequence >= MAX_SEQUENCE) {
                markErrorLocked(session, "Превышен лимит 100000 access-записей на прогон");
                return -1;
            }
            return ++session.lastSequence;
        }
    }

    public void endRequest(RunSession session) {
        Objects.requireNonNull(session, "session не может быть null");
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

    private void onDelivered(UUID runId, int count) {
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

    private void markError(UUID runId, String safeReason) {
        Objects.requireNonNull(runId, "runId не может быть null");
        synchronized (lock) {
            RunSession session = sessions.get(runId);
            if (session != null) {
                markErrorLocked(session, safeReason);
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
        if (session.state == RuntimeStatus.StateEnum.CLOSING
                && session.inFlight == 0
                && session.deliveredCount >= session.lastSequence) {
            session.state = RuntimeStatus.StateEnum.CLOSED;
            lock.notifyAll();
        }
    }

    private void markErrorLocked(RunSession session, String safeReason) {
        if (session.state != RuntimeStatus.StateEnum.ERROR && session.state != RuntimeStatus.StateEnum.CLOSED) {
            session.state = RuntimeStatus.StateEnum.ERROR;
            session.error = sanitizeError(safeReason);
            lock.notifyAll();
        }
    }

    private boolean modeMatchesProfile(RunSetup.ModeEnum requestedMode) {
        if (requestedMode == null) {
            return false;
        }
        return switch (shopMode) {
            case PROTECTED -> requestedMode == RunSetup.ModeEnum.PROTECTED;
            case VULNERABLE -> requestedMode == RunSetup.ModeEnum.VULNERABLE;
        };
    }

    private static String sanitizeError(@Nullable String reason) {
        if (reason == null || reason.isBlank()) {
            return "Ошибка обработки прогона";
        }
        return reason.length() <= MAX_ERROR_LENGTH ? reason : reason.substring(0, MAX_ERROR_LENGTH);
    }

    public record PrepareResult(RuntimeStatus status, boolean created) {
    }

    public record CloseResult(RuntimeStatus status, boolean completed) {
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
        private final RunSetup.ModeEnum mode;
        private final Instant businessTimeBase;
        private final Instant deadlineAt;
        private RuntimeStatus.StateEnum state = RuntimeStatus.StateEnum.PREPARED;
        private int inFlight;
        private int lastSequence;
        private int deliveredCount;
        private @Nullable String error;

        private RunSession(UUID runId, RunSetup setup) {
            this.runId = runId;
            this.mode = setup.getMode();
            this.businessTimeBase = setup.getBusinessTimeBase().toInstant();
            this.deadlineAt = setup.getDeadlineAt().toInstant();
        }

        public UUID runId() {
            return runId;
        }

        private boolean matchesSetup(RunSetup other) {
            return mode == other.getMode()
                    && businessTimeBase.equals(other.getBusinessTimeBase().toInstant())
                    && deadlineAt.equals(other.getDeadlineAt().toInstant());
        }

        private boolean isActive() {
            return state == RuntimeStatus.StateEnum.PREPARED
                    || state == RuntimeStatus.StateEnum.OPEN
                    || state == RuntimeStatus.StateEnum.CLOSING
                    || inFlight > 0;
        }

        private RuntimeStatus toStatus(UUID instanceId) {
            return new RuntimeStatus(instanceId, state, lastSequence).error(error);
        }
    }
}
