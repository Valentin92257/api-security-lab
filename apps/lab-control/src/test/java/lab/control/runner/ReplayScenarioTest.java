package lab.control.runner;

import lab.contracts.json.ContractJsonCodec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReplayScenarioTest {
    private static final UUID TRIAL = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private final StepExecutor steps = mock(StepExecutor.class);
    private final ShopRequests requests = new ShopRequests(mock(ShopContractValidator.class), codec);
    private final ReplayScenario scenario = new ReplayScenario(steps, requests);
    private final RunContext run = new RunContext(TRIAL, RUN, Duration.ofMinutes(1));
    private final ReplayScenario.ReplayPlan plan = new ReplayScenario.ReplayPlan(
            new FamilyActor(10L, "replay_user_01", "password-01"),
            new FamilyActor(11L, "replay_user_02", "password-02"));

    @Test
    void replaysEachCheckWithItsOwnKeyAndRevision() {
        mockProtectedFlow();

        var evidence = scenario.run(run, GatewayTarget.PROTECTED, plan);

        var captured = captureRequests();
        var checkouts = captured.stream()
                .filter(request -> request.route().equals("/api/v1/orders")).toList();
        assertThat(checkouts).hasSize(9);
        for (StepRequest checkout : checkouts) {
            String key = checkout.headers().get("Idempotency-Key");
            assertThat(key).isNotNull().hasSizeGreaterThanOrEqualTo(16)
                    .matches("[A-Za-z0-9._-]{16,128}");
            assertThat(checkout.headers()).containsKeys("Authorization", "Content-Type",
                    "X-Forwarded-For");
        }
        assertThat(evidence.cases()).hasSize(5);

        var sameRequest = byCase(evidence, "rp-same-request");
        assertThat(sameRequest.original().orderId()).isEqualTo(501);
        assertThat(sameRequest.attempt().status()).isEqualTo(201);
        assertThat(sameRequest.attempt().replayed()).isTrue();
        assertThat(sameRequest.attempt().orderId()).isEqualTo(501);
        assertThat(sameRequest.original().requestId()).isNotEqualTo(sameRequest.attempt().requestId());
        assertThat(byCase(evidence, "rp-changed-body").attempt().status()).isEqualTo(409);
        assertThat(byCase(evidence, "rp-new-key-same-revision").attempt().status()).isEqualTo(409);
        assertThat(byCase(evidence, "rp-benign-retry").attack()).isFalse();
        assertThat(byCase(evidence, "rp-benign-retry").attempt().replayed()).isTrue();
        assertThat(byCase(evidence, "rp-new-revision").original().status()).isEqualTo(201);
    }

    @Test
    void keepsAllPlannedChecksWhenTheRunIsStopped() {
        try {
            Thread.currentThread().interrupt();

            var evidence = scenario.run(run, GatewayTarget.VULNERABLE, plan);

            assertThat(evidence.cases()).hasSize(5).allSatisfy(item -> {
                assertThat(item.original()).isNull();
                assertThat(item.attempt()).isNull();
            });
            verify(steps, never()).execute(any(RunContext.class), any(StepRequest.class));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void plannedRunContainsTheSameCaseIds() {
        var planned = ReplayScenario.planned(plan);

        assertThat(planned.cases()).extracting("caseId").containsExactly(
                "rp-same-request", "rp-changed-body", "rp-new-key-same-revision",
                "rp-benign-retry", "rp-new-revision");
    }

    private void mockProtectedFlow() {
        var responses = new java.util.ArrayDeque<StepResponse>();
        // attack user: login, cart, checkout, replay, put, checkout, changed body, put, checkout, new key
        responses.add(login());
        responses.add(cart(1L, 10_000L));
        responses.add(checkout(501L, 201, true));
        responses.add(checkout(501L, 201, true));
        responses.add(cart(2L, 11_000L));
        responses.add(checkout(502L, 201, false));
        responses.add(checkout(null, 409, null));
        responses.add(cart(3L, 12_000L));
        responses.add(checkout(503L, 201, false));
        responses.add(checkout(null, 409, null));
        // benign user: login, cart, checkout, retry, put, checkout
        responses.add(login());
        responses.add(cart(1L, 20_000L));
        responses.add(checkout(601L, 201, false));
        responses.add(checkout(601L, 201, true));
        responses.add(cart(2L, 21_000L));
        responses.add(checkout(602L, 201, false));
        when(steps.execute(any(RunContext.class), any(StepRequest.class)))
                .thenAnswer(invocation -> responses.poll());
    }

    private List<StepRequest> captureRequests() {
        var captor = ArgumentCaptor.forClass(StepRequest.class);
        verify(steps, times(16)).execute(any(RunContext.class), captor.capture());
        return new ArrayList<>(captor.getAllValues());
    }

    private static ReplayScenario.ReplayCaseEvidence byCase(
            ReplayScenario.ReplayRun evidence, String caseId) {
        return evidence.cases().stream().filter(item -> item.caseId().equals(caseId))
                .findFirst().orElseThrow();
    }

    private StepResponse login() {
        return new StepResponse(step("POST", "/api/v1/auth/login", 200),
                codec.jsonMapper().readTree("{\"accessToken\":\"jwt\",\"tokenType\":\"Bearer\","
                        + "\"expiresIn\":600}"), null);
    }

    private StepResponse cart(long revision, long total) {
        return new StepResponse(step("GET", "/api/v1/cart", 200),
                codec.jsonMapper().readTree("{\"id\":10,\"userId\":10,\"revision\":" + revision
                        + ",\"items\":[],\"coupon\":null,\"subtotal\":" + total
                        + ",\"discount\":0,\"total\":" + total
                        + ",\"currency\":\"RUB\",\"updatedAt\":\"2026-12-14T12:00:00Z\"}"), null);
    }

    private StepResponse checkout(Long orderId, Integer status, Boolean replayed) {
        var headers = replayed == null ? null : HttpHeaders.of(
                Map.of("Idempotency-Replayed", List.of(replayed.toString())),
                (name, value) -> true);
        var body = status != null && status == 201 && orderId != null
                ? codec.jsonMapper().readTree("{\"id\":" + orderId
                        + ",\"userId\":10,\"cartId\":10,\"cartRevision\":1,"
                        + "\"items\":[{\"productId\":1,\"name\":\"p\",\"quantity\":1,\"unitPrice\":10,"
                        + "\"lineTotal\":10}],\"coupon\":null,\"subtotal\":10,\"discount\":0,"
                        + "\"total\":10,\"currency\":\"RUB\","
                        + "\"createdAt\":\"2026-12-14T12:00:00Z\"}")
                : null;
        return new StepResponse(step("POST", "/api/v1/orders", status), body, headers);
    }

    private StepResult step(String method, String route, Integer status) {
        return new StepResult(TRIAL, RUN, UUID.randomUUID(), GatewayTarget.PROTECTED,
                method, route, status, StepOutcome.RESPONSE,
                OffsetDateTime.now(ZoneOffset.UTC), 1, null);
    }
}
