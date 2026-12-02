package lab.shop.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import lab.contracts.detector.model.AccessLog;
import lab.contracts.detector.model.LogBatch;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.json.ContractPayloadTooLargeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DetectorLogShipperTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final String SHOP_TOKEN = "super-secret-shop-detector-token-12345";
    private static final String HASH = "a".repeat(64);

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private HttpServer server;
    private URI serverUri;
    private DetectorLogShipper shipper;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        serverUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopAll() {
        if (shipper != null) {
            shipper.stop();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Немедленно доставляет одиночную запись с Bearer-токеном и валидным LogBatch")
    void deliversSingleEntryImmediatelyWithBearerAndValidBatch() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        BlockingQueue<ReceivedRequest> received = new LinkedBlockingQueue<>();

        server.createContext("/internal/v1/runs/" + runId + "/log-batches", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            received.add(new ReceivedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("X-Request-Id"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    codec.read(body, LogBatch.class)
            ));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });

        shipper = createShipper(defaultProperties(100, 100, 2));
        shipper.start();

        CountDownLatch delivered = new CountDownLatch(1);
        AtomicInteger deliveredCount = new AtomicInteger();
        AtomicReference<String> error = new AtomicReference<>();

        boolean queued = shipper.enqueue(runId, sampleLog(1, requestId), listener(delivered, deliveredCount, error));
        assertThat(queued).isTrue();
        assertThat(delivered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(deliveredCount.get()).isEqualTo(1);
        assertThat(error.get()).isNull();

        ReceivedRequest request = received.poll(2, TimeUnit.SECONDS);
        assertThat(request).isNotNull();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.authorization()).isEqualTo("Bearer " + SHOP_TOKEN);
        assertThat(UUID.fromString(request.xRequestId())).isNotNull();
        assertThat(request.contentType()).startsWith("application/json");
        assertThat(request.batch().getProducer()).isEqualTo(LogBatch.ProducerEnum.SHOP);
        assertThat(request.batch().getEntries()).hasSize(1);
        assertThat(request.batch().getEntries().getFirst().getRequestId()).isEqualTo(requestId);
        assertThat(request.batch().getEntries().getFirst().getSequence()).isEqualTo(1);
    }

    @Test
    @DisplayName("Группирует накопившиеся записи одного run в один LogBatch")
    void batchesQueuedEntriesForSameRun() throws Exception {
        UUID runId = UUID.randomUUID();
        CountDownLatch firstBatchStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstBatch = new CountDownLatch(1);
        List<LogBatch> batches = Collections.synchronizedList(new ArrayList<>());

        server.createContext("/internal/v1/runs/" + runId + "/log-batches", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            LogBatch batch = codec.read(body, LogBatch.class);
            batches.add(batch);
            if (batches.size() == 1) {
                firstBatchStarted.countDown();
                awaitQuietly(releaseFirstBatch);
            }
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });

        shipper = createShipper(defaultProperties(10, 100, 1));
        shipper.start();

        AtomicInteger totalDelivered = new AtomicInteger();
        CountDownLatch allDelivered = new CountDownLatch(1);
        DetectorLogShipper.DeliveryListener listener = new DetectorLogShipper.DeliveryListener() {
            @Override
            public void onDelivered(UUID id, int count) {
                if (totalDelivered.addAndGet(count) == 4) {
                    allDelivered.countDown();
                }
            }

            @Override
            public void onError(UUID id, String safeReason) {
                allDelivered.countDown();
            }
        };

        // Первая запись занимает воркер; пока сервер её держит, 3 следующие накапливаются в очереди.
        shipper.enqueue(runId, sampleLog(1, UUID.randomUUID()), listener);
        assertThat(firstBatchStarted.await(5, TimeUnit.SECONDS)).isTrue();
        shipper.enqueue(runId, sampleLog(2, UUID.randomUUID()), listener);
        shipper.enqueue(runId, sampleLog(3, UUID.randomUUID()), listener);
        shipper.enqueue(runId, sampleLog(4, UUID.randomUUID()), listener);
        releaseFirstBatch.countDown();

        assertThat(allDelivered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(totalDelivered.get()).isEqualTo(4);
        assertThat(batches).hasSize(2);
        assertThat(batches.get(0).getEntries()).extracting(AccessLog::getSequence).containsExactly(1);
        assertThat(batches.get(1).getEntries()).extracting(AccessLog::getSequence).containsExactly(2, 3, 4);
    }

    @Test
    @DisplayName("Фиксирует ошибку без отправки при превышении байтового лимита пачки")
    void reportsErrorWhenBatchExceedsPayloadLimit() throws Exception {
        UUID runId = UUID.randomUUID();
        AtomicInteger serverCalls = new AtomicInteger();

        server.createContext("/internal/v1/runs/" + runId + "/log-batches", exchange -> {
            serverCalls.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });

        ContractJsonCodec oversizedCodec = new ContractJsonCodec() {
            @Override
            public <T> byte[] writeAsBytes(T value) {
                throw new ContractPayloadTooLargeException("Симуляция превышения лимита размера");
            }
        };

        DetectorProperties props = defaultProperties(10, 100, 0);
        shipper = new DetectorLogShipper(props, LoggingConfiguration.createDetectorClient(props), oversizedCodec);
        shipper.start();

        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger deliveredCount = new AtomicInteger();
        AtomicReference<String> error = new AtomicReference<>();

        shipper.enqueue(runId, sampleLog(1, UUID.randomUUID()), listener(done, deliveredCount, error));
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(deliveredCount.get()).isZero();
        assertThat(serverCalls.get()).isZero();
        assertThat(error.get()).contains("размер");
    }

    @Test
    @DisplayName("Повторяет ту же пачку при временном 503 и подтверждает доставку после 204")
    void retriesSameBatchOnTransientServerError() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        AtomicInteger attempts = new AtomicInteger();
        List<LogBatch> receivedBatches = Collections.synchronizedList(new ArrayList<>());

        server.createContext("/internal/v1/runs/" + runId + "/log-batches", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            receivedBatches.add(codec.read(body, LogBatch.class));
            int attempt = attempts.incrementAndGet();
            int status = attempt < 3 ? 503 : 204;
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });

        shipper = createShipper(defaultProperties(100, 100, 3));
        shipper.start();

        CountDownLatch delivered = new CountDownLatch(1);
        AtomicInteger deliveredCount = new AtomicInteger();
        AtomicReference<String> error = new AtomicReference<>();

        shipper.enqueue(runId, sampleLog(1, requestId), listener(delivered, deliveredCount, error));
        assertThat(delivered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(error.get()).isNull();
        assertThat(deliveredCount.get()).isEqualTo(1);
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(receivedBatches).hasSize(3);
        assertThat(receivedBatches.get(0)).isEqualTo(receivedBatches.get(1)).isEqualTo(receivedBatches.get(2));
    }

    @Test
    @DisplayName("Не повторяет фатальную 409/401 ошибку и не пишет токен в логи")
    void doesNotRetryFatalClientErrorAndNeverLogsShopToken() throws Exception {
        UUID runId = UUID.randomUUID();
        AtomicInteger attempts = new AtomicInteger();

        server.createContext("/internal/v1/runs/" + runId + "/log-batches", exchange -> {
            exchange.getRequestBody().readAllBytes();
            attempts.incrementAndGet();
            exchange.sendResponseHeaders(409, -1);
            exchange.close();
        });

        Logger shipperLogger = (Logger) LoggerFactory.getLogger("lab.detector.shipper");
        List<String> loggedMessages = Collections.synchronizedList(new ArrayList<>());
        AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                loggedMessages.add(event.getFormattedMessage());
            }
        };
        appender.start();
        shipperLogger.addAppender(appender);

        try {
            shipper = createShipper(defaultProperties(100, 100, 3));
            shipper.start();

            CountDownLatch done = new CountDownLatch(1);
            AtomicInteger deliveredCount = new AtomicInteger();
            AtomicReference<String> error = new AtomicReference<>();

            shipper.enqueue(runId, sampleLog(1, UUID.randomUUID()), listener(done, deliveredCount, error));
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(attempts.get()).isEqualTo(1);
            assertThat(deliveredCount.get()).isZero();
            assertThat(error.get()).contains("409");
            assertThat(loggedMessages).isNotEmpty();
            assertThat(loggedMessages).allSatisfy(msg -> assertThat(msg).doesNotContain(SHOP_TOKEN));
        } finally {
            shipperLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("Сообщает об ошибке после исчерпания всех попыток повтора")
    void reportsErrorAfterRetriesExhausted() throws Exception {
        UUID runId = UUID.randomUUID();
        AtomicInteger attempts = new AtomicInteger();

        server.createContext("/internal/v1/runs/" + runId + "/log-batches", (HttpExchange exchange) -> {
            exchange.getRequestBody().readAllBytes();
            attempts.incrementAndGet();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });

        shipper = createShipper(defaultProperties(100, 100, 2));
        shipper.start();

        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger deliveredCount = new AtomicInteger();
        AtomicReference<String> error = new AtomicReference<>();

        shipper.enqueue(runId, sampleLog(1, UUID.randomUUID()), listener(done, deliveredCount, error));
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(deliveredCount.get()).isZero();
        assertThat(error.get()).contains("503");
    }

    @Test
    @DisplayName("Отклоняет постановку в очередь при отсутствии токена или переполнении очереди")
    void reportsErrorWhenTokenMissingOrQueueFull() throws Exception {
        UUID runId = UUID.randomUUID();
        DetectorProperties withoutToken = new DetectorProperties(
                serverUri, "", Duration.ofSeconds(1), Duration.ofSeconds(2),
                10, 10, 0, Duration.ofMillis(10), Duration.ofMillis(50));
        DetectorLogShipper tokenlessShipper = createShipper(withoutToken);
        tokenlessShipper.start();
        try {
            CountDownLatch errorLatch = new CountDownLatch(1);
            AtomicReference<String> error = new AtomicReference<>();
            boolean queued = tokenlessShipper.enqueue(
                    runId, sampleLog(1, UUID.randomUUID()), listener(errorLatch, new AtomicInteger(), error));
            assertThat(queued).isFalse();
            assertThat(error.get()).contains("Токен");
        } finally {
            tokenlessShipper.stop();
        }

        CountDownLatch workerBusy = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        server.createContext("/internal/v1/runs/" + runId + "/log-batches", exchange -> {
            exchange.getRequestBody().readAllBytes();
            workerBusy.countDown();
            awaitQuietly(releaseWorker);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });

        shipper = createShipper(defaultProperties(10, 1, 0));
        shipper.start();
        DetectorLogShipper.DeliveryListener noop = listener(new CountDownLatch(1), new AtomicInteger(), new AtomicReference<>());
        assertThat(shipper.enqueue(runId, sampleLog(1, UUID.randomUUID()), noop)).isTrue();
        assertThat(workerBusy.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(shipper.enqueue(runId, sampleLog(2, UUID.randomUUID()), noop)).isTrue();

        AtomicReference<String> overflowError = new AtomicReference<>();
        boolean thirdQueued = shipper.enqueue(
                runId, sampleLog(3, UUID.randomUUID()), listener(new CountDownLatch(1), new AtomicInteger(), overflowError));
        releaseWorker.countDown();

        assertThat(thirdQueued).isFalse();
        assertThat(overflowError.get()).contains("очередь");
    }

    @Test
    @DisplayName("Отклоняет некорректные настройки DetectorProperties")
    void rejectsInvalidDetectorProperties() {
        assertThatThrownBy(() -> new DetectorProperties(
                serverUri, "bad token", Duration.ofSeconds(1), Duration.ofSeconds(2),
                100, 100, 1, Duration.ofMillis(10), Duration.ofMillis(50)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new DetectorProperties(
                serverUri, SHOP_TOKEN, Duration.ofSeconds(1), Duration.ofSeconds(2),
                100, 100, 1, Duration.ofSeconds(3), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private DetectorLogShipper createShipper(DetectorProperties properties) {
        DetectorClient client = LoggingConfiguration.createDetectorClient(properties);
        return new DetectorLogShipper(properties, client, codec);
    }

    private DetectorProperties defaultProperties(int maxBatchSize, int queueCapacity, int maxRetries) {
        return new DetectorProperties(
                serverUri,
                SHOP_TOKEN,
                Duration.ofSeconds(1),
                Duration.ofSeconds(2),
                maxBatchSize,
                queueCapacity,
                maxRetries,
                Duration.ofMillis(10),
                Duration.ofMillis(50)
        );
    }

    private static AccessLog sampleLog(int sequence, UUID requestId) {
        return new AccessLog()
                .sequence(sequence)
                .requestId(requestId)
                .time(T0.atOffset(ZoneOffset.UTC))
                .remoteAddr("198.51.100.7")
                .user(7L)
                .method("GET")
                .path("/api/v1/orders/123")
                .route("/api/v1/orders/{orderId}")
                .status(200)
                .bytes(162L)
                .requestTime(0.012)
                .userAgent("lab-runner/1.0")
                .reqHash(HASH);
    }

    private static DetectorLogShipper.DeliveryListener listener(CountDownLatch done,
                                                                AtomicInteger deliveredCount,
                                                                AtomicReference<String> error) {
        return new DetectorLogShipper.DeliveryListener() {
            @Override
            public void onDelivered(UUID runId, int count) {
                deliveredCount.addAndGet(count);
                done.countDown();
            }

            @Override
            public void onError(UUID runId, String safeReason) {
                error.set(safeReason);
                done.countDown();
            }
        };
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Истёк таймаут ожидания тестового барьера");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record ReceivedRequest(String method, String authorization, String xRequestId,
                                   String contentType, LogBatch batch) {
    }
}
