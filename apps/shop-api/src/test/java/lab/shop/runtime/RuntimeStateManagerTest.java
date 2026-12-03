package lab.shop.runtime;

import lab.contracts.runtime.model.RunSetup;
import lab.contracts.runtime.model.RuntimeStatus;
import lab.shop.api.exception.ConflictException;
import lab.shop.api.exception.NotFoundException;
import lab.shop.application.BusinessClock;
import lab.shop.application.ShopImplementation;
import lab.shop.application.ShopMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuntimeStateManagerTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant BUSINESS_BASE = Instant.parse("2026-05-01T12:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-05-01T13:00:00Z");

    @Test
    @DisplayName("Выполняет полный жизненный цикл PREPARED -> OPEN -> CLOSED и обновляет BusinessClock")
    void executesFullLifecycleAndSetsBusinessClock() {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, false, Duration.ofSeconds(2), businessClock);
        UUID runId = UUID.randomUUID();
        RunSetup setup = runSetup(RunSetup.ModeEnum.PROTECTED);

        assertThat(manager.tryBeginRequest().decision())
                .isEqualTo(RuntimeStateManager.AdmissionDecision.PASS_WITHOUT_RUN);

        RuntimeStateManager.PrepareResult created = manager.prepare(runId, setup);
        assertThat(created.created()).isTrue();
        assertThat(created.status().getInstanceId()).isEqualTo(manager.instanceId());
        assertThat(created.status().getState()).isEqualTo(RuntimeStatus.StateEnum.PREPARED);
        assertThat(created.status().getLastSequence()).isZero();
        assertThat(businessClock.now()).isEqualTo(BUSINESS_BASE);

        // В PREPARED бизнес-запросы не допускаются.
        assertThat(manager.tryBeginRequest().decision())
                .isEqualTo(RuntimeStateManager.AdmissionDecision.REJECTED);

        // Повтор prepare с теми же параметрами идемпотентен (200).
        RuntimeStateManager.PrepareResult replayed = manager.prepare(runId, setup);
        assertThat(replayed.created()).isFalse();
        assertThat(replayed.status().getState()).isEqualTo(RuntimeStatus.StateEnum.PREPARED);

        RuntimeStatus opened = manager.open(runId);
        assertThat(opened.getState()).isEqualTo(RuntimeStatus.StateEnum.OPEN);
        assertThat(manager.open(runId).getState()).isEqualTo(RuntimeStatus.StateEnum.OPEN);

        RuntimeStateManager.Admission admission = manager.tryBeginRequest();
        assertThat(admission.decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.ADMITTED);
        RuntimeStateManager.RunSession session = admission.session();
        assertThat(session).isNotNull();
        int seq = manager.allocateSequence(session);
        assertThat(seq).isEqualTo(1);
        manager.deliveryListener().onDelivered(runId, 1);
        manager.endRequest(session);

        RuntimeStateManager.CloseResult closed = manager.close(runId);
        assertThat(closed.completed()).isTrue();
        assertThat(closed.status().getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSED);
        assertThat(closed.status().getLastSequence()).isEqualTo(1);

        // Повтор close безопасен; повтор open запрещён; после CLOSED можно подготовить новый run.
        assertThat(manager.close(runId).status().getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSED);
        assertThatThrownBy(() -> manager.open(runId)).isInstanceOf(ConflictException.class);
        assertThat(manager.tryBeginRequest().decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.REJECTED);

        UUID nextRunId = UUID.randomUUID();
        RuntimeStateManager.PrepareResult next = manager.prepare(nextRunId, setup);
        assertThat(next.created()).isTrue();
        assertThat(next.status().getState()).isEqualTo(RuntimeStatus.StateEnum.PREPARED);
    }

    @Test
    @DisplayName("Отклоняет несовпадающий mode, изменённый setup и второй активный прогон с 409")
    void rejectsMismatchedModeAlteredSetupAndOverlappingRun() {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, false, Duration.ofSeconds(1), businessClock);
        UUID runId = UUID.randomUUID();

        assertThatThrownBy(() -> manager.prepare(runId, runSetup(RunSetup.ModeEnum.VULNERABLE)))
                .isInstanceOf(ConflictException.class);

        manager.prepare(runId, runSetup(RunSetup.ModeEnum.PROTECTED));

        RunSetup alteredSetup = new RunSetup(
                RunSetup.ModeEnum.PROTECTED,
                OffsetDateTime.ofInstant(BUSINESS_BASE.plusSeconds(60), ZoneOffset.UTC),
                OffsetDateTime.ofInstant(DEADLINE, ZoneOffset.UTC)
        );
        assertThatThrownBy(() -> manager.prepare(runId, alteredSetup))
                .isInstanceOf(ConflictException.class);

        assertThatThrownBy(() -> manager.prepare(UUID.randomUUID(), runSetup(RunSetup.ModeEnum.PROTECTED)))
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
        manager.prepare(runId, runSetup(RunSetup.ModeEnum.VULNERABLE));
        manager.open(runId);

        RuntimeStateManager.Admission admission = manager.tryBeginRequest();
        RuntimeStateManager.RunSession session = admission.session();
        assertThat(session).isNotNull();

        CompletableFuture<RuntimeStateManager.CloseResult> closeFuture =
                CompletableFuture.supplyAsync(() -> manager.close(runId));

        // Дожидаемся, пока close() переведёт прогон в CLOSING.
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (manager.getStatus(runId).getState() != RuntimeStatus.StateEnum.CLOSING
                && System.nanoTime() < waitDeadline) {
            Thread.onSpinWait();
        }
        assertThat(manager.getStatus(runId).getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSING);
        assertThat(manager.tryBeginRequest().decision()).isEqualTo(RuntimeStateManager.AdmissionDecision.REJECTED);

        int seq = manager.allocateSequence(session);
        assertThat(seq).isEqualTo(1);
        manager.endRequest(session);
        // Запрос завершён (inFlight=0), но запись ещё не подтверждена Detector -> всё ещё CLOSING.
        assertThat(manager.getStatus(runId).getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSING);

        manager.deliveryListener().onDelivered(runId, 1);

        RuntimeStateManager.CloseResult result = closeFuture.get(3, TimeUnit.SECONDS);
        assertThat(result.completed()).isTrue();
        assertThat(result.status().getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSED);
        assertThat(result.status().getLastSequence()).isEqualTo(1);
    }

    @Test
    @DisplayName("Переводит прогон в ERROR при ошибке доставки или превышении лимита 100000 записей")
    void transitionsToErrorOnDeliveryFailureOrSequenceLimit() throws Exception {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, false, Duration.ofSeconds(2), businessClock);
        UUID runId = UUID.randomUUID();
        manager.prepare(runId, runSetup(RunSetup.ModeEnum.PROTECTED));
        manager.open(runId);

        RuntimeStateManager.Admission admission = manager.tryBeginRequest();
        RuntimeStateManager.RunSession session = admission.session();
        assertThat(session).isNotNull();
        assertThat(manager.allocateSequence(session)).isEqualTo(1);
        manager.endRequest(session);

        CompletableFuture<RuntimeStateManager.CloseResult> closeFuture =
                CompletableFuture.supplyAsync(() -> manager.close(runId));
        manager.deliveryListener().onError(runId, "Detector отклонил пачку логов со статусом HTTP 409");

        RuntimeStateManager.CloseResult result = closeFuture.get(2, TimeUnit.SECONDS);
        assertThat(result.completed()).isTrue();
        assertThat(result.status().getState()).isEqualTo(RuntimeStatus.StateEnum.ERROR);
        assertThat(result.status().getError()).contains("409");

        // После ERROR можно запустить новый прогон; проверяем лимит 100000 записей.
        UUID limitRunId = UUID.randomUUID();
        manager.prepare(limitRunId, runSetup(RunSetup.ModeEnum.PROTECTED));
        manager.open(limitRunId);
        RuntimeStateManager.RunSession limitSession = manager.tryBeginRequest().session();
        assertThat(limitSession).isNotNull();
        for (int i = 1; i <= RuntimeStateManager.MAX_SEQUENCE; i++) {
            assertThat(manager.allocateSequence(limitSession)).isEqualTo(i);
        }
        assertThat(manager.allocateSequence(limitSession)).isEqualTo(-1);
        RuntimeStatus failed = manager.getStatus(limitRunId);
        assertThat(failed.getState()).isEqualTo(RuntimeStatus.StateEnum.ERROR);
        assertThat(failed.getError()).contains("100000");
        manager.endRequest(limitSession);
    }

    @Test
    @DisplayName("Закрывает PREPARED без open, отдаёт 202 по таймауту close и принимает эквивалентный часовой пояс")
    void handlesPreparedCloseTimeoutAndEquivalentTimezone() {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, false, Duration.ofMillis(50), businessClock);

        // Закрытие напрямую из PREPARED без open -> сразу CLOSED с lastSequence=0.
        UUID preparedOnlyRun = UUID.randomUUID();
        manager.prepare(preparedOnlyRun, runSetup(RunSetup.ModeEnum.PROTECTED));
        RunSetup sameInstantOtherOffset = new RunSetup(
                RunSetup.ModeEnum.PROTECTED,
                OffsetDateTime.ofInstant(BUSINESS_BASE, ZoneOffset.ofHours(3)),
                OffsetDateTime.ofInstant(DEADLINE, ZoneOffset.ofHours(-5))
        );
        RuntimeStateManager.PrepareResult replayed = manager.prepare(preparedOnlyRun, sameInstantOtherOffset);
        assertThat(replayed.created()).isFalse();

        RuntimeStateManager.CloseResult closedFromPrepared = manager.close(preparedOnlyRun);
        assertThat(closedFromPrepared.completed()).isTrue();
        assertThat(closedFromPrepared.status().getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSED);
        assertThat(closedFromPrepared.status().getLastSequence()).isZero();

        // Таймаут ожидания close при незавершённом in-flight -> completed=false (HTTP 202 CLOSING).
        UUID timedOutRun = UUID.randomUUID();
        manager.prepare(timedOutRun, runSetup(RunSetup.ModeEnum.PROTECTED));
        manager.open(timedOutRun);
        RuntimeStateManager.RunSession session = manager.tryBeginRequest().session();
        assertThat(session).isNotNull();

        RuntimeStateManager.CloseResult pending = manager.close(timedOutRun);
        assertThat(pending.completed()).isFalse();
        assertThat(pending.status().getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSING);

        manager.endRequest(session);
        assertThat(manager.getStatus(timedOutRun).getState()).isEqualTo(RuntimeStatus.StateEnum.CLOSED);
    }

    @Test
    @DisplayName("Не разрешает новый prepare и ждёт в close, пока у аварийного ERROR-прогона есть in-flight")
    void blocksPrepareAndWaitsInCloseWhileErrorRunHasInFlightRequests() throws Exception {
        BusinessClock businessClock = new BusinessClock(Clock.fixed(T0, ZoneOffset.UTC));
        RuntimeStateManager manager = createManager(ShopMode.PROTECTED, false, Duration.ofSeconds(2), businessClock);
        UUID failedRun = UUID.randomUUID();
        manager.prepare(failedRun, runSetup(RunSetup.ModeEnum.PROTECTED));
        manager.open(failedRun);

        RuntimeStateManager.RunSession session = manager.tryBeginRequest().session();
        assertThat(session).isNotNull();

        String longError = "Ошибка доставки: " + "x".repeat(600);
        manager.deliveryListener().onError(failedRun, longError);
        RuntimeStatus errorStatus = manager.getStatus(failedRun);
        assertThat(errorStatus.getState()).isEqualTo(RuntimeStatus.StateEnum.ERROR);
        assertThat(errorStatus.getError()).hasSize(500);

        // Пока старый in-flight ещё выполняется, новый run начинать нельзя.
        assertThatThrownBy(() -> manager.prepare(UUID.randomUUID(), runSetup(RunSetup.ModeEnum.PROTECTED)))
                .isInstanceOf(ConflictException.class);

        CompletableFuture<RuntimeStateManager.CloseResult> closeFuture =
                CompletableFuture.supplyAsync(() -> manager.close(failedRun));
        Thread.sleep(40L);
        assertThat(closeFuture).isNotDone();

        manager.endRequest(session);
        RuntimeStateManager.CloseResult closed = closeFuture.get(2, TimeUnit.SECONDS);
        assertThat(closed.completed()).isTrue();
        assertThat(closed.status().getState()).isEqualTo(RuntimeStatus.StateEnum.ERROR);

        // После обнуления in-flight новый прогон подготавливается без конфликта.
        RuntimeStateManager.PrepareResult next = manager.prepare(UUID.randomUUID(), runSetup(RunSetup.ModeEnum.PROTECTED));
        assertThat(next.created()).isTrue();
        assertThat(next.status().getState()).isEqualTo(RuntimeStatus.StateEnum.PREPARED);
    }

    private static RuntimeStateManager createManager(ShopMode mode,
                                                     boolean requireOpenRun,
                                                     Duration closeTimeout,
                                                     BusinessClock businessClock) {
        ShopImplementation implementation = () -> mode;
        RuntimeProperties properties = new RuntimeProperties("runtime-token", requireOpenRun, closeTimeout);
        return new RuntimeStateManager(implementation, properties, businessClock);
    }

    private static RunSetup runSetup(RunSetup.ModeEnum mode) {
        return new RunSetup(
                mode,
                OffsetDateTime.ofInstant(BUSINESS_BASE, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(DEADLINE, ZoneOffset.UTC)
        );
    }
}
