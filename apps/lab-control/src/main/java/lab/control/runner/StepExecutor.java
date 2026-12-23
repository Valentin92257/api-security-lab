package lab.control.runner;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpHeaders;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import lab.contracts.json.ContractValidationException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class StepExecutor {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final long MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final Set<String> HEADERS = Set.of(
            "authorization", "content-type", "idempotency-key", "x-forwarded-for");

    private final HttpClient client;
    private final StepResultSink results;
    private final ShopContractValidator contracts;

    public StepExecutor(@Qualifier("runnerClient") HttpClient client, StepResultSink results,
                        ShopContractValidator contracts) {
        this.client = client;
        this.results = results;
        this.contracts = contracts;
    }

    public StepResponse execute(RunContext run, StepRequest step) {
        Objects.requireNonNull(run);
        if (run.isStopped()) {
            throw new CancellationException("Run is stopped");
        }
        PreparedStep prepared = prepare(step);
        var pending = run.dispatch(() -> client.sendAsync(prepared.request(), bodyHandler()));
        return runStep(run, prepared, pending);
    }

    /**
     * Одновременная отправка ограниченной группы шагов (для сценариев гонок): все запросы
     * уходят параллельно с общими deadline, отменой и бюджетом прогона; каждый шаг
     * валидируется и сохраняется отдельно, как при последовательном исполнении.
     */
    public List<StepResponse> executeConcurrent(RunContext run, List<StepRequest> batch) {
        Objects.requireNonNull(run);
        if (batch == null || batch.isEmpty() || batch.size() > RunContext.maxConcurrentSteps()) {
            throw new IllegalArgumentException("Invalid step group");
        }
        if (run.isStopped()) {
            throw new CancellationException("Run is stopped");
        }
        List<PreparedStep> prepared = new ArrayList<>(batch.size());
        for (StepRequest step : batch) {
            prepared.add(prepare(step));
        }
        List<CompletableFuture<HttpResponse<byte[]>>> pending = run.dispatchGroup(prepared.stream()
                .<Supplier<CompletableFuture<HttpResponse<byte[]>>>>map(item ->
                        () -> client.sendAsync(item.request(), bodyHandler()))
                .toList());
        try {
            List<StepResponse> responses = new ArrayList<>(pending.size());
            for (int i = 0; i < pending.size(); i++) {
                responses.add(complete(run, prepared.get(i), pending.get(i)));
            }
            return responses;
        } catch (RuntimeException | Error error) {
            run.fail();
            throw error;
        } finally {
            for (var future : pending) {
                run.release(future);
            }
        }
    }

    private static HttpResponse.BodyHandler<byte[]> bodyHandler() {
        return HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_RESPONSE_BYTES);
    }

    private StepResponse runStep(RunContext run, PreparedStep prepared,
                                 CompletableFuture<HttpResponse<byte[]>> pending) {
        try {
            return complete(run, prepared, pending);
        } catch (RuntimeException | Error error) {
            run.fail();
            throw error;
        } finally {
            run.release(pending);
        }
    }

    private StepResponse complete(RunContext run, PreparedStep prepared,
                                  CompletableFuture<HttpResponse<byte[]>> pending) {
        Integer status = null;
        StepOutcome outcome;
        JsonNode responseBody = null;
        HttpHeaders headers = null;
        boolean interrupted = false;
        try {
            try {
                var response = pending.get(Math.min(TIMEOUT.toNanos(), run.remainingNanos()), TimeUnit.NANOSECONDS);
                status = response.statusCode();
                headers = response.headers();
                outcome = status >= 300 && status < 400 ? StepOutcome.REDIRECT_REJECTED : StepOutcome.RESPONSE;
                if (outcome == StepOutcome.RESPONSE) {
                    try {
                        responseBody = contracts.validateResponse(prepared.operation(), status, response.headers(),
                                response.body(), prepared.requestId());
                    } catch (ContractValidationException error) {
                        outcome = StepOutcome.CONTRACT_VIOLATION;
                    }
                }
            } catch (TimeoutException error) {
                pending.cancel(true);
                if (run.remainingNanos() == 0) {
                    run.timeout();
                }
                outcome = StepOutcome.TIMEOUT;
            } catch (CancellationException error) {
                if (!run.isStopped()) {
                    run.cancel();
                }
                outcome = run.timedOut() ? StepOutcome.TIMEOUT : StepOutcome.INTERRUPTED;
            } catch (ExecutionException error) {
                outcome = error.getCause() instanceof HttpTimeoutException ? StepOutcome.TIMEOUT : StepOutcome.IO_ERROR;
            } catch (InterruptedException error) {
                run.cancel();
                outcome = StepOutcome.INTERRUPTED;
                interrupted = true;
            }
            StepResult result = new StepResult(run.trialId(), run.runId(), prepared.requestId(),
                    prepared.step().target(), prepared.step().method(), prepared.route().getRawPath(),
                    status, outcome, prepared.startedAt(),
                    Duration.ofNanos(System.nanoTime() - prepared.startedNanos()).toMillis(),
                    orderEvidence(prepared.operation(), outcome, status, responseBody));
            results.save(result);
            run.record(result);
            return new StepResponse(result, responseBody, headers);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private OrderEvidence orderEvidence(ShopRoute operation, StepOutcome outcome, Integer status, JsonNode body) {
        boolean orderBody = outcome == StepOutcome.RESPONSE && body != null
                && operation == ShopRoute.ORDER && Integer.valueOf(200).equals(status)
                || outcome == StepOutcome.RESPONSE && body != null
                && operation == ShopRoute.CHECKOUT && Integer.valueOf(201).equals(status);
        return orderBody ? OrderEvidence.from(body) : null;
    }

    private PreparedStep prepare(StepRequest step) {
        URI route = ShopRoute.parse(step.route());
        ShopRoute operation = ShopRoute.match(step.method(), route);
        UUID requestId = UUID.randomUUID();
        var builder = HttpRequest.newBuilder(step.target().resolve(route))
                .timeout(TIMEOUT)
                .header("X-Request-Id", requestId.toString())
                .header("Accept", "application/json");
        Set<String> names = new HashSet<>();
        step.headers().forEach((name, value) -> {
            String normalized = name.toLowerCase(Locale.ROOT);
            if (!HEADERS.contains(normalized) || !names.add(normalized)) {
                throw new IllegalArgumentException("Unsupported step header");
            }
            try {
                builder.header(name, value);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("Invalid step header");
            }
        });
        var body = step.body() == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(step.body());
        HttpRequest request = builder.method(step.method(), body).build();
        return new PreparedStep(step, route, operation, requestId, request,
                OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS), System.nanoTime());
    }

    private record PreparedStep(StepRequest step, URI route, ShopRoute operation, UUID requestId,
                                HttpRequest request, OffsetDateTime startedAt, long startedNanos) {
    }
}
