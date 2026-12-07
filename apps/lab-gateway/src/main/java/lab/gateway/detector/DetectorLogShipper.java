package lab.gateway.detector;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import lab.contracts.detector.model.AccessLog;
import lab.contracts.detector.model.LogBatch;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.json.ContractValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(GatewayDetectorProperties.class)
public class DetectorLogShipper implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger("lab.detector.shipper");

    private final GatewayDetectorProperties properties;
    private final ContractJsonCodec codec;
    private final BlockingQueue<Queued> queue;
    private final AtomicBoolean running = new AtomicBoolean();
    private final HttpClient client;
    private volatile Thread worker;

    public DetectorLogShipper(GatewayDetectorProperties properties, ContractJsonCodec codec) {
        this.properties = properties;
        this.codec = codec;
        this.queue = new LinkedBlockingQueue<>(properties.queueCapacity());
        this.client = HttpClient.newBuilder().connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.of(null)).build();
    }

    public void enqueue(UUID runId, AccessLog entry, DeliveryListener listener) {
        if (properties.token().isEmpty()) {
            listener.failed(runId, "Detector token for Gateway is not configured");
        } else if (!running.get()) {
            listener.failed(runId, "Detector log shipper is stopped");
        } else if (!queue.offer(new Queued(runId, entry, listener))) {
            LOG.atError().addKeyValue("runId", runId).addKeyValue("sequence", entry.getSequence())
                    .log("detector_queue_full");
            listener.failed(runId, "Detector delivery queue is full");
        }
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            worker = Thread.ofPlatform().daemon().name("gateway-detector-shipper").start(this::loop);
        }
    }

    @Override
    public void stop() {
        if (running.compareAndSet(true, false)) {
            Thread current = worker;
            if (current == null) {
                return;
            }
            if (queue.isEmpty()) {
                current.interrupt();
            }
            try {
                current.join(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        client.close();
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE / 2;
    }

    private void loop() {
        var drained = new ArrayList<Queued>(properties.maxBatchSize());
        while (running.get() || !queue.isEmpty()) {
            drained.clear();
            try {
                Queued first = running.get() ? queue.poll(200, TimeUnit.MILLISECONDS) : queue.poll();
                if (first == null) {
                    continue;
                }
                drained.add(first);
                queue.drainTo(drained, properties.maxBatchSize() - 1);
                Map<UUID, List<Queued>> byRun = new LinkedHashMap<>();
                drained.forEach(item -> byRun.computeIfAbsent(item.runId(), run -> new ArrayList<>()).add(item));
                byRun.forEach(this::deliver);
            } catch (InterruptedException interrupted) {
                if (!running.get() && queue.isEmpty()) {
                    return;
                }
            } catch (RuntimeException failure) {
                LOG.atError().addKeyValue("error", failure.getClass().getSimpleName()).log("detector_shipper_failed");
                drained.forEach(item -> item.listener().failed(item.runId(), "Detector delivery failed"));
            }
        }
    }

    private void deliver(UUID runId, List<Queued> items) {
        DeliveryListener listener = items.getFirst().listener();
        List<AccessLog> entries = items.stream().map(Queued::entry).toList();
        int first = entries.getFirst().getSequence();
        int last = entries.getLast().getSequence();
        byte[] payload;
        try {
            payload = codec.writeAsBytes(new LogBatch(LogBatch.ProducerEnum.GATEWAY, entries));
        } catch (ContractValidationException invalid) {
            report(runId, first, last, entries.size(), "contract", invalid.getClass().getSimpleName());
            listener.failed(runId, "Access log batch does not match the contract");
            return;
        }
        String failure = send(runId, payload);
        if (failure == null) {
            listener.delivered(runId, entries.size());
        } else {
            report(runId, first, last, entries.size(), "delivery", failure);
            listener.failed(runId, "Detector delivery failed: " + failure);
        }
    }

    private String send(UUID runId, byte[] payload) {
        Duration delay = properties.retryInitialDelay();
        String failure = null;
        for (int attempt = 0; attempt <= properties.maxRetries(); attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return failure;
                }
                delay = delay.multipliedBy(2).compareTo(properties.retryMaxDelay()) > 0
                        ? properties.retryMaxDelay() : delay.multipliedBy(2);
            }
            try {
                int status = client.send(request(runId, payload), HttpResponse.BodyHandlers.discarding()).statusCode();
                if (status == 204) {
                    return null;
                }
                failure = "HTTP " + status;
                if (status != 429 && status < 500) {
                    return failure;
                }
            } catch (IOException unavailable) {
                failure = unavailable.getClass().getSimpleName();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
        }
        return failure;
    }

    private HttpRequest request(UUID runId, byte[] payload) {
        String origin = properties.url().toString().replaceAll("/$", "");
        return HttpRequest.newBuilder(URI.create(origin + "/internal/v1/runs/" + runId + "/log-batches"))
                .timeout(properties.requestTimeout())
                .header("Authorization", "Bearer " + properties.token())
                .header("Content-Type", "application/json")
                .header("X-Request-Id", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
    }

    private static void report(UUID runId, int first, int last, int count, String stage, String failure) {
        LOG.atError().addKeyValue("runId", runId).addKeyValue("firstSequence", first)
                .addKeyValue("lastSequence", last).addKeyValue("count", count).addKeyValue("stage", stage)
                .addKeyValue("failure", failure).log("detector_delivery_failed");
    }

    public interface DeliveryListener {
        void delivered(UUID runId, int count);

        void failed(UUID runId, String safeReason);
    }

    private record Queued(UUID runId, AccessLog entry, DeliveryListener listener) {
    }
}
