package lab.shop.runtime;

import lab.shop.api.exception.ConflictException;
import lab.shop.api.exception.NotFoundException;
import lab.shop.application.BusinessClock;
import lab.shop.application.ShopImplementation;
import lab.shop.application.ShopMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuntimeStateManagerTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant BUSINESS_BASE = Instant.parse("2026-05-01T12:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-05-01T13:00:00Z");

    @Test
    @DisplayName("Listener создания прогона вызывается только при первом prepare")
    void runLifecycleListenerCalledOnlyOnCreatedRun() {
        AtomicInteger prepared = new AtomicInteger();
        AtomicReference<UUID> preparedRunId = new AtomicReference<>();
        RunLifecycleListener listener = runId -> {
            prepared.incrementAndGet();
            preparedRunId.set(runId);
        };
        RuntimeStateManager manager = createManager(
                ShopMode.PROTECTED, false, Duration.ofSeconds(2), new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC)));
        manager.addRunLifecycleListener(listener);
        UUID runId = UUID.randomUUID();
        RuntimeStateManager.RunContext context = runContext(ShopMode.PROTECTED);

        RuntimeStateManager.PrepareResult created = manager.prepare(runId, context);
        assertThat(created.created()).isTrue();
        assertThat(prepared).hasValue(1);
        assertThat(preparedRunId).hasValue(runId);

        RuntimeStateManager.PrepareResult replayed = manager.prepare(runId, context);
        assertThat(replayed.created()).isFalse();
        assertThat(prepared).hasValue(1);
    }

    @Test
    @DisplayName("Выполняет полный жизненный цикл PREPARED -> OPEN -> CLOSED и обновляет BusinessClock")
    void executesFullLifecycleAndSetsBusinessClock() {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, false, Duration.ofSeconds(2), businessClock);
        UUID runId = UUID.randomUUID();
        RuntimeStateManager.RunContext context = runContext(ShopMode.PROTECTED);

        // При requireOpenRun=false pre-run запрос учитывается и блокирует prepare до завершения.
        RuntimeStateManager.Admission preRun = manager.tryBeginRequest();
        assertThat(preRun.decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.PASS_WITHOUT_RUN);
        assertThatThrownBy(() -> manager.prepare(runId, context)).isInstanceOf(ConflictException.class);
        manager.finishRequest(preRun, _ -> {
            throw new AssertionError("Для PASS_WITHOUT_RUN публикация AccessLog не должна вызываться");
        });

        RuntimeStateManager.PrepareResult created = manager.prepare(runId, context);
        assertThat(created.created()).isTrue();
        assertThat(created.status().instanceId()).isEqualTo(manager.instanceId());
        assertThat(created.status().state()).isEqualTo(RuntimeStateManager.State.PREPARED);
        assertThat(created.status().lastSequence()).isZero();
        assertThat(businessClock.now()).isEqualTo(BUSINESS_BASE);

        // В PREPARED бизнес-запросы не допускаются.
        assertThat(manager.tryBeginRequest().decision())
                .isEqualTo(RuntimeStateManager.AdmissionDecision.REJECTED);

        // Повтор prepare с теми же параметрами идемпотентен (200).
        RuntimeStateManager.PrepareResult replayed = manager.prepare(runId, context);
        assertThat(replayed.created()).isFalse();
        assertThat(replayed.status().state()).isEqualTo(RuntimeStateManager.State.PREPARED);

        RuntimeStateManager.StatusSnapshot opened = manager.open(runId);
        assertThat(opened.state()).isEqualTo(RuntimeStateManager.State.OPEN);
        assertThat(manager.open(runId).state()).isEqualTo(RuntimeStateManager.State.OPEN);

        RuntimeStateManager.Admission admission = manager.tryBeginRequest();
        assertThat(admission.decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.ADMITTED);
        AtomicInteger publishedSequence = new AtomicInteger();
        manager.finishRequest(admission, seq -> {
            publishedSequence.set(seq);
            manager.onLogDelivered(runId, 1);
        });
        assertThat(publishedSequence.get()).isEqualTo(1);

        RuntimeStateManager.CloseResult closed = manager.close(runId);
        assertThat(closed.completed()).isTrue();
        assertThat(closed.status().state()).isEqualTo(RuntimeStateManager.State.CLOSED);
        assertThat(closed.status().lastSequence()).isEqualTo(1);

        // Повтор close безопасен; повтор open запрещён; после CLOSED можно подготовить новый run.
        assertThat(manager.close(runId).status().state()).isEqualTo(RuntimeStateManager.State.CLOSED);
        assertThatThrownBy(() -> manager.open(runId)).isInstanceOf(ConflictException.class);
        assertThat(manager.tryBeginRequest().decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.REJECTED);

        UUID nextRunId = UUID.randomUUID();
        RuntimeStateManager.PrepareResult next = manager.prepare(nextRunId, context);
        assertThat(next.created()).isTrue();
        assertThat(next.status().state()).isEqualTo(RuntimeStateManager.State.PREPARED);
    }

    @Test
    @DisplayName("Отклоняет несовпадающий mode, изменённый контекст и второй активный прогон с 409")
    void rejectsMismatchedModeAlteredSetupAndOverlappingRun() {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, true, Duration.ofSeconds(1), businessClock);
        UUID runId = UUID.randomUUID();

        assertThatThrownBy(() -> manager.prepare(runId, runContext(ShopMode.VULNERABLE)))
                .isInstanceOf(ConflictException.class);

        manager.prepare(runId, runContext(ShopMode.PROTECTED));

        RuntimeStateManager.RunContext alteredContext = new RuntimeStateManager.RunContext(
                ShopMode.PROTECTED,
                BUSINESS_BASE.plusSeconds(60),
                DEADLINE
        );
        assertThatThrownBy(() -> manager.prepare(runId, alteredContext))
                .isInstanceOf(ConflictException.class);

        assertThatThrownBy(() -> manager.prepare(UUID.randomUUID(), runContext(ShopMode.PROTECTED)))
                .isInstanceOf(ConflictException.class);

        assertThatThrownBy(() -> manager.getStatus(UUID.randomUUID()))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("Ожидает завершения in-flight и доставки всех записей перед переходом в CLOSED")
    void waitsForInFlightAndDeliveryBeforeClosing() throws Exception {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.VULNERABLE, true, Duration.ofSeconds(3), businessClock);
        assertThat(manager.tryBeginRequest().decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.REJECTED);

        UUID runId = UUID.randomUUID();
        manager.prepare(runId, runContext(ShopMode.VULNERABLE));
        manager.open(runId);

        RuntimeStateManager.Admission admission = manager.tryBeginRequest();
        assertThat(admission.decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.ADMITTED);

        CompletableFuture<RuntimeStateManager.CloseResult> closeFuture =
                CompletableFuture.supplyAsync(() -> manager.close(runId));

        // Дожидаемся, пока close() переведёт прогон в CLOSING.
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (manager.getStatus(runId).state() != RuntimeStateManager.State.CLOSING
                && System.nanoTime() < waitDeadline) {
            Thread.onSpinWait();
        }
        assertThat(manager.getStatus(runId).state()).isEqualTo(RuntimeStateManager.State.CLOSING);
        assertThat(manager.tryBeginRequest().decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.REJECTED);

        AtomicInteger publishedSequence = new AtomicInteger();
        manager.finishRequest(admission, publishedSequence::set);
        assertThat(publishedSequence.get()).isEqualTo(1);
        // Запрос завершён (inFlight=0), но запись ещё не подтверждена Detector -> всё ещё CLOSING.
        assertThat(manager.getStatus(runId).state()).isEqualTo(RuntimeStateManager.State.CLOSING);

        manager.onLogDelivered(runId, 1);

        RuntimeStateManager.CloseResult result = closeFuture.get(3, TimeUnit.SECONDS);
        assertThat(result.completed()).isTrue();
        assertThat(result.status().state()).isEqualTo(RuntimeStateManager.State.CLOSED);
        assertThat(result.status().lastSequence()).isEqualTo(1);
    }

    @Test
    @DisplayName("Переводит прогон в ERROR при ошибке доставки, ошибке формирования записи или превышении лимита 100000")
    void transitionsToErrorOnDeliveryFailureOrSequenceLimit() throws Exception {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, true, Duration.ofSeconds(2), businessClock);
        UUID runId = UUID.randomUUID();
        manager.prepare(runId, runContext(ShopMode.PROTECTED));
        manager.open(runId);

        RuntimeStateManager.Admission admission = manager.tryBeginRequest();
        manager.finishRequest(admission, _ -> {
        });

        CompletableFuture<RuntimeStateManager.CloseResult> closeFuture =
                CompletableFuture.supplyAsync(() -> manager.close(runId));
        manager.onLogError(runId, "Detector отклонил пачку логов со статусом HTTP 409");

        RuntimeStateManager.CloseResult result = closeFuture.get(2, TimeUnit.SECONDS);
        assertThat(result.completed()).isTrue();
        assertThat(result.status().state()).isEqualTo(RuntimeStateManager.State.ERROR);
        assertThat(result.status().error()).contains("409");

        // Локальная ошибка при публикации AccessLog также переводит прогон в ERROR и освобождает inFlight.
        UUID localFailRun = UUID.randomUUID();
        manager.prepare(localFailRun, runContext(ShopMode.PROTECTED));
        manager.open(localFailRun);
        RuntimeStateManager.Admission localFailAdmission = manager.tryBeginRequest();
        manager.finishRequest(localFailAdmission, _ -> {
            throw new IllegalStateException("secret-must-not-leak");
        });
        RuntimeStateManager.StatusSnapshot localFailed = manager.getStatus(localFailRun);
        assertThat(localFailed.state()).isEqualTo(RuntimeStateManager.State.ERROR);
        assertThat(localFailed.error())
                .contains("IllegalStateException")
                .doesNotContain("secret-must-not-leak");

        // После ERROR можно запустить новый прогон; проверяем лимит 100000 записей.
        UUID limitRunId = UUID.randomUUID();
        manager.prepare(limitRunId, runContext(ShopMode.PROTECTED));
        manager.open(limitRunId);
        AtomicInteger lastSeq = new AtomicInteger();
        for (int i = 1; i <= RuntimeStateManager.MAX_SEQUENCE; i++) {
            RuntimeStateManager.Admission req = manager.tryBeginRequest();
            manager.finishRequest(req, lastSeq::set);
            assertThat(lastSeq.get()).isEqualTo(i);
        }
        RuntimeStateManager.Admission overflowReq = manager.tryBeginRequest();
        AtomicInteger overflowCalls = new AtomicInteger();
        manager.finishRequest(overflowReq, _ -> overflowCalls.incrementAndGet());
        assertThat(overflowCalls.get()).isZero();
        RuntimeStateManager.StatusSnapshot failed = manager.getStatus(limitRunId);
        assertThat(failed.state()).isEqualTo(RuntimeStateManager.State.ERROR);
        assertThat(failed.error()).contains("100000");
    }

    @Test
    @DisplayName("Закрывает PREPARED без open и отдаёт 202 по таймауту close при активном in-flight")
    void handlesPreparedCloseAndCloseTimeout() {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, true, Duration.ofMillis(50), businessClock);

        // Закрытие напрямую из PREPARED без open -> сразу CLOSED с lastSequence=0.
        UUID preparedOnlyRun = UUID.randomUUID();
        manager.prepare(preparedOnlyRun, runContext(ShopMode.PROTECTED));

        RuntimeStateManager.CloseResult closedFromPrepared = manager.close(preparedOnlyRun);
        assertThat(closedFromPrepared.completed()).isTrue();
        assertThat(closedFromPrepared.status().state()).isEqualTo(RuntimeStateManager.State.CLOSED);
        assertThat(closedFromPrepared.status().lastSequence()).isZero();

        // Таймаут ожидания close при незавершённом in-flight -> completed=false (HTTP 202 CLOSING).
        UUID timedOutRun = UUID.randomUUID();
        manager.prepare(timedOutRun, runContext(ShopMode.PROTECTED));
        manager.open(timedOutRun);
        RuntimeStateManager.Admission admission = manager.tryBeginRequest();

        RuntimeStateManager.CloseResult pending = manager.close(timedOutRun);
        assertThat(pending.completed()).isFalse();
        assertThat(pending.status().state()).isEqualTo(RuntimeStateManager.State.CLOSING);

        manager.finishRequest(admission, _ -> manager.onLogDelivered(timedOutRun, 1));
        assertThat(manager.getStatus(timedOutRun).state()).isEqualTo(RuntimeStateManager.State.CLOSED);
    }

    @Test
    @DisplayName("Не разрешает новый prepare и ждёт в close, пока у аварийного ERROR-прогона есть in-flight")
    void blocksPrepareAndWaitsInCloseWhileErrorRunHasInFlightRequests() throws Exception {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, true, Duration.ofSeconds(2), businessClock);
        UUID failedRun = UUID.randomUUID();
        manager.prepare(failedRun, runContext(ShopMode.PROTECTED));
        manager.open(failedRun);

        RuntimeStateManager.Admission admission = manager.tryBeginRequest();

        String longError = "Ошибка доставки: " + "x".repeat(600);
        manager.onLogError(failedRun, longError);
        RuntimeStateManager.StatusSnapshot errorStatus = manager.getStatus(failedRun);
        assertThat(errorStatus.state()).isEqualTo(RuntimeStateManager.State.ERROR);
        assertThat(errorStatus.error()).hasSize(500);

        // Пока старый in-flight ещё выполняется, новый run начинать нельзя.
        assertThatThrownBy(() -> manager.prepare(UUID.randomUUID(), runContext(ShopMode.PROTECTED)))
                .isInstanceOf(ConflictException.class);

        CompletableFuture<RuntimeStateManager.CloseResult> closeFuture =
                CompletableFuture.supplyAsync(() -> manager.close(failedRun));
        Thread.sleep(40L);
        assertThat(closeFuture).isNotDone();

        manager.finishRequest(admission, _ -> {
        });
        RuntimeStateManager.CloseResult closed = closeFuture.get(2, TimeUnit.SECONDS);
        assertThat(closed.completed()).isTrue();
        assertThat(closed.status().state()).isEqualTo(RuntimeStateManager.State.ERROR);

        // После обнуления in-flight новый прогон подготавливается без конфликта.
        RuntimeStateManager.PrepareResult next = manager.prepare(UUID.randomUUID(), runContext(ShopMode.PROTECTED));
        assertThat(next.created()).isTrue();
        assertThat(next.status().state()).isEqualTo(RuntimeStateManager.State.PREPARED);
    }

    private static RuntimeStateManager createManager(ShopMode mode,
                                                     boolean requireOpenRun,
                                                     Duration closeTimeout,
                                                     BusinessClock businessClock) {
        ShopImplementation implementation = () -> mode;
        RuntimeProperties properties = new RuntimeProperties("runtime-token", requireOpenRun, closeTimeout);
        return new RuntimeStateManager(implementation, properties, businessClock);
    }

    private static RuntimeStateManager.RunContext runContext(ShopMode mode) {
        return new RuntimeStateManager.RunContext(mode, BUSINESS_BASE, DEADLINE);
    }
}
