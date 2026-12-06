package lab.shop.logging;

import lab.contracts.detector.model.AccessLog;
import lab.contracts.detector.model.LogBatch;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.json.ContractPayloadTooLargeException;
import lab.contracts.json.ContractValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Асинхронный доставщик пачек {@link LogBatch} в Detector.
 * Работает в отдельном фоновом потоке, чтобы не блокировать бизнес-HTTP, и не отбрасывает записи молча.
 */
@Component
public class DetectorLogShipper implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger("lab.detector.shipper");
    private static final long SHUTDOWN_JOIN_TIMEOUT_MS = 5_000L;

    private final DetectorProperties properties;
    private final DetectorClient client;
    private final ContractJsonCodec codec;
    private final BlockingQueue<QueuedEntry> queue;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread workerThread;

    public DetectorLogShipper(DetectorProperties properties, DetectorClient client, ContractJsonCodec codec) {
        this.properties = Objects.requireNonNull(properties, "properties не может быть null");
        this.client = Objects.requireNonNull(client, "client не может быть null");
        this.codec = Objects.requireNonNull(codec, "codec не может быть null");
        this.queue = new LinkedBlockingQueue<>(properties.queueCapacity());
    }

    /**
     * Помещает итоговую запись в очередь асинхронной доставки в Detector.
     *
     * @return {@code true}, если запись принята в очередь; {@code false}, если доставка невозможна
     * (в этом случае сразу вызывается {@link DeliveryListener#onError(UUID, String)}).
     */
    public boolean enqueue(UUID runId, AccessLog entry, DeliveryListener listener) {
        Objects.requireNonNull(runId, "runId не может быть null");
        Objects.requireNonNull(entry, "entry не может быть null");
        Objects.requireNonNull(listener, "listener не может быть null");

        if (!properties.hasShopToken()) {
            listener.onError(runId, "Токен доставки в Detector не настроен");
            return false;
        }
        if (!running.get()) {
            listener.onError(runId, "Доставщик логов в Detector остановлен");
            return false;
        }
        QueuedEntry queued = new QueuedEntry(runId, entry, listener);
        boolean offered = queue.offer(queued);
        if (!offered) {
            log.error("Очередь доставки access-логов в Detector переполнена: runId={}, sequence={}",
                    runId, entry.getSequence());
            listener.onError(runId, "Переполнена очередь доставки access-логов в Detector");
            return false;
        }
        if (!running.get() && queue.remove(queued)) {
            listener.onError(runId, "Доставщик логов в Detector остановлен");
            return false;
        }
        return true;
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            this.workerThread = Thread.ofPlatform()
                    .daemon(true)
                    .name("shop-detector-shipper")
                    .start(this::runLoop);
        }
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        Thread worker = this.workerThread;
        if (worker == null) {
            return;
        }
        if (queue.isEmpty()) {
            worker.interrupt();
        }
        try {
            worker.join(SHUTDOWN_JOIN_TIMEOUT_MS);
            if (worker.isAlive()) {
                worker.interrupt();
                worker.join(1_000L);
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        // Низкая фаза: при остановке Tomcat завершает входящие запросы раньше, чем остановится доставщик.
        return Integer.MIN_VALUE / 2;
    }

    private void runLoop() {
        List<QueuedEntry> drained = new ArrayList<>(properties.maxBatchSize());
        while (running.get() || !queue.isEmpty()) {
            drained.clear();
            try {
                QueuedEntry first = running.get() ? queue.take() : queue.poll();
                if (first == null) {
                    continue;
                }
                drained.add(first);
                if (properties.maxBatchSize() > 1) {
                    queue.drainTo(drained, properties.maxBatchSize() - 1);
                }
                dispatchDrained(drained);
            } catch (InterruptedException _) {
                if (!running.get() && queue.isEmpty()) {
                    Thread.currentThread().interrupt();
                    break;
                }
            } catch (RuntimeException e) {
                log.error("Непредвиденная ошибка фонового доставщика access-логов: {}", e.getClass().getSimpleName());
            }
        }
    }

    private void dispatchDrained(List<QueuedEntry> drained) {
        Map<BatchKey, List<AccessLog>> grouped = new LinkedHashMap<>();
        for (QueuedEntry item : drained) {
            BatchKey key = new BatchKey(item.runId(), item.listener());
            grouped.computeIfAbsent(key, _ -> new ArrayList<>()).add(item.entry());
        }
        for (Map.Entry<BatchKey, List<AccessLog>> group : grouped.entrySet()) {
            BatchKey key = group.getKey();
            deliverBatch(key.runId(), group.getValue(), key.listener());
        }
    }

    private void deliverBatch(UUID runId, List<AccessLog> entries, DeliveryListener listener) {
        byte[] payload;
        try {
            LogBatch batch = new LogBatch(LogBatch.ProducerEnum.SHOP, entries);
            payload = codec.writeAsBytes(batch);
        } catch (ContractPayloadTooLargeException _) {
            log.error("Пачка AccessLog превышает предельный размер: runId={}, count={}", runId, entries.size());
            listener.onError(runId, "Пачка AccessLog превышает допустимый размер");
            return;
        } catch (ContractValidationException _) {
            log.error("Пачка AccessLog не прошла проверку контракта: runId={}, count={}", runId, entries.size());
            listener.onError(runId, "Запись AccessLog не соответствует контракту");
            return;
        }

        int firstSeq = entries.getFirst().getSequence();
        int lastSeq = entries.getLast().getSequence();
        try {
            ResponseEntity<Void> response = client.ingestLogs(runId, payload);
            if (response.getStatusCode().value() != 204) {
                throw new IllegalStateException("Неожиданный HTTP-статус Detector: " + response.getStatusCode().value());
            }
            listener.onDelivered(runId, entries.size());
        } catch (RuntimeException e) {
            handleDeliveryFailure(runId, firstSeq, lastSeq, entries.size(), e, listener);
        }
    }

    private void handleDeliveryFailure(UUID runId,
                                       int firstSeq,
                                       int lastSeq,
                                       int count,
                                       Throwable cause,
                                       DeliveryListener listener) {
        if (cause instanceof HttpStatusCodeException statusException) {
            int status = statusException.getStatusCode().value();
            log.error("Ошибка доставки LogBatch в Detector: runId={}, sequences={}..{}, count={}, status={}",
                    runId, firstSeq, lastSeq, count, status);
            listener.onError(runId, "Detector отклонил пачку логов со статусом HTTP " + status);
            return;
        }
        log.error("Ошибка доставки LogBatch в Detector: runId={}, sequences={}..{}, count={}, error={}",
                runId, firstSeq, lastSeq, count, cause.getClass().getSimpleName());
        listener.onError(runId, "Не удалось доставить пачку логов в Detector: " + cause.getClass().getSimpleName());
    }

    public interface DeliveryListener {

        void onDelivered(UUID runId, int count);

        void onError(UUID runId, String safeReason);
    }

    private record QueuedEntry(UUID runId, AccessLog entry, DeliveryListener listener) {
    }

    private record BatchKey(UUID runId, DeliveryListener listener) {
    }
}
