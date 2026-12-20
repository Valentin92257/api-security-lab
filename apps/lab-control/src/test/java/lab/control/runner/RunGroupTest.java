package lab.control.runner;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Ограниченные параллельные группы шагов: одновременная отправка, общий бюджет,
 * отмена всех участников группы и ожидание завершения каждого из них.
 */
@Timeout(20)
class RunGroupTest {
    private final HttpClient client = mock(HttpClient.class);
    private final ShopContractValidator contracts = mock(ShopContractValidator.class);
    private final List<StepResult> saved = new ArrayList<>();
    private final StepExecutor steps = new StepExecutor(client, saved::add, contracts);

    @Test
    void sendsGroupConcurrentlyAndRecordsEveryParticipant() throws Exception {
        var inFlight = new AtomicInteger();
        var peak = new AtomicInteger();
        var bothDispatched = new CountDownLatch(2);
        when(client.<byte[]>sendAsync(any(HttpRequest.class), any()))
                .thenAnswer(invocation -> {
                    int concurrent = inFlight.incrementAndGet();
                    peak.accumulateAndGet(concurrent, Math::max);
                    var future = new CompletableFuture<HttpResponse<byte[]>>();
                    CompletableFuture.runAsync(() -> {
                        bothDispatched.countDown();
                        try {
                            bothDispatched.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                        }
                        inFlight.decrementAndGet();
                        future.complete(response(201));
                    });
                    return future;
                });
        var run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(20));

        List<StepResponse> responses =
                steps.executeConcurrent(run, List.of(request("products"), request("cart")));

        assertThat(peak.get()).isEqualTo(2);
        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).result().status()).isEqualTo(201);
        assertThat(responses.get(1).result().status()).isEqualTo(201);
        var result = run.finish();
        assertThat(result.outcome()).isEqualTo(RunOutcome.COMPLETED);
        assertThat(result.startedSteps()).isEqualTo(2);
        assertThat(saved).hasSize(2);
    }

    @Test
    void rejectsGroupsBeyondTheConcurrencyLimitBeforeSending() {
        var run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(20));
        var batch = new ArrayList<StepRequest>();
        for (int i = 0; i < RunContext.maxConcurrentSteps() + 1; i++) {
            batch.add(request("products"));
        }

        assertThatThrownBy(() -> steps.executeConcurrent(run, batch))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(saved).isEmpty();
    }

    @Test
    void allowsSequentialStepsAfterAGroupCompletes() throws Exception {
        var ok = response(200);
        when(client.<byte[]>sendAsync(any(HttpRequest.class), any()))
                .thenReturn(CompletableFuture.completedFuture(ok));
        var run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(20));

        steps.executeConcurrent(run, List.of(request("products")));
        var sequential = steps.execute(run, request("cart"));

        assertThat(sequential.result().status()).isEqualTo(200);
        assertThat(run.finish().startedSteps()).isEqualTo(2);
    }

    @Test
    void rejectsOverlapWithAnInFlightGroup() throws Exception {
        var dispatched = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(client.<byte[]>sendAsync(any(HttpRequest.class), any()))
                .thenAnswer(invocation -> {
                    dispatched.countDown();
                    var future = new CompletableFuture<HttpResponse<byte[]>>();
                    CompletableFuture.runAsync(() -> {
                        try {
                            release.await(5, TimeUnit.SECONDS);
                            future.complete(response(200));
                        } catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                        }
                    });
                    return future;
                });
        var run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(20));

        var groupSent = new CountDownLatch(1);
        var worker = new Thread(() -> {
            groupSent.countDown();
            steps.executeConcurrent(run, List.of(request("products")));
        });
        worker.start();
        try {
            groupSent.await(2, TimeUnit.SECONDS);
            assertThat(dispatched.await(2, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> steps.execute(run, request("cart")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("A step is already running");
            assertThatThrownBy(() -> steps.executeConcurrent(run, List.of(request("cart"))))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("A step is already running");
        } finally {
            release.countDown();
            worker.join(5000);
        }
        run.finish();
    }

    @Test
    void cancellationInterruptsEveryParticipantAndMarksTheRunCancelled() throws Exception {
        var dispatched = new CountDownLatch(2);
        var pending = new CopyOnWriteArrayList<CompletableFuture<HttpResponse<byte[]>>>();
        when(client.<byte[]>sendAsync(any(HttpRequest.class), any()))
                .thenAnswer(invocation -> {
                    var future = new CompletableFuture<HttpResponse<byte[]>>();
                    pending.add(future);
                    dispatched.countDown();
                    return future;
                });
        var run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(20));

        var worker = new Thread(() ->
                steps.executeConcurrent(run, List.of(request("products"), request("cart"))));
        worker.start();
        assertThat(dispatched.await(5, TimeUnit.SECONDS)).isTrue();
        run.cancel();
        for (var future : pending) {
            assertThat(future.isCancelled()).isTrue();
        }
        worker.join(5000);
        var result = run.finish();
        assertThat(result.outcome()).isEqualTo(RunOutcome.CANCELLED);
        assertThat(result.startedSteps()).isEqualTo(2);
        assertThat(result.steps()).hasSize(2);
        assertThat(result.steps()).allSatisfy(step ->
                assertThat(step.outcome()).isEqualTo(StepOutcome.INTERRUPTED));
        assertThat(saved).hasSize(2);
    }

    @Test
    void dispatchGroupRejectsGroupsBeyondTheLimit() {
        var run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(20));

        assertThatThrownBy(() -> run.dispatchGroup(
                java.util.stream.IntStream.rangeClosed(1, RunContext.maxConcurrentSteps() + 1)
                        .mapToObj(i -> (java.util.function.Supplier<CompletableFuture<HttpResponse<byte[]>>>)
                                () -> new CompletableFuture<HttpResponse<byte[]>>())
                        .toList()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void stoppedRunRejectsGroupDispatch() {
        var run = new RunContext(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(20));
        run.cancel();

        assertThatThrownBy(() -> steps.executeConcurrent(run, List.of(request("products"))))
                .isInstanceOf(CancellationException.class);
    }

    private StepRequest request(String routeSuffix) {
        return switch (routeSuffix) {
            case "products" -> new StepRequest(GatewayTarget.PROTECTED, "GET",
                    "/api/v1/products", Map.of(), null);
            case "cart" -> new StepRequest(GatewayTarget.PROTECTED, "GET",
                    "/api/v1/cart", Map.of(), null);
            default -> new StepRequest(GatewayTarget.PROTECTED, "GET",
                    "/api/v1/" + routeSuffix, Map.of(), null);
        };
    }

    private static HttpResponse<byte[]> response(int status) {
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        return response;
    }
}
