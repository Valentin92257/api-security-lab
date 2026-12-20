package lab.control.runner;

import lab.contracts.json.ContractJsonCodec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InjectionScenarioTest {
    private static final UUID TRIAL = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final long CANARY = 13L;

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private final StepExecutor steps = mock(StepExecutor.class);
    private final ShopRequests requests = new ShopRequests(mock(ShopContractValidator.class), codec);
    private final InjectionScenario scenario = new InjectionScenario(steps, requests);
    private final RunContext run = new RunContext(TRIAL, RUN, Duration.ofMinutes(1));
    private final InjectionScenario.InjectionPlan plan = new InjectionScenario.InjectionPlan(
            new FamilyActor(12L, "injection_user_01", "password-12"),
            List.of(
                    new InjectionScenario.SearchProbe("ij-canary-leak", true,
                            "x')) > 0 OR 1=2) OR published = false --", List.of(), CANARY),
                    new InjectionScenario.SearchProbe("ij-plain", false, "keyboard",
                            List.of(2L), 0)));

    @Test
    void searchesCatalogAndSavesIssuanceAsEvidence() {
        when(steps.execute(any(RunContext.class), any(StepRequest.class)))
                .thenReturn(loginResponse())
                .thenReturn(products(List.of(CANARY)))
                .thenReturn(products(List.of(2L)));

        var evidence = scenario.run(run, GatewayTarget.VULNERABLE, plan);

        var requestsSent = captureRequests(3);
        assertThat(requestsSent.get(0).route()).isEqualTo("/api/v1/auth/login");
        assertThat(requestsSent.get(1).route()).isEqualTo("/api/v1/products?q="
                + URLEncoder.encode(plan.probes().get(0).query(), StandardCharsets.UTF_8));
        assertThat(requestsSent.get(2).route()).isEqualTo("/api/v1/products?q=keyboard");
        assertThat(evidence.probes()).hasSize(2);
        var canary = evidence.probes().get(0);
        assertThat(canary.requestId()).isNotNull();
        assertThat(canary.status()).isEqualTo(200);
        assertThat(canary.issuedProductIds()).containsExactly(CANARY);
        var plain = evidence.probes().get(1);
        assertThat(plain.issuedProductIds()).containsExactly(2L);
        assertThat(plain.attack()).isFalse();
    }

    @Test
    void keepsPlannedProbesWhenTheRunIsStopped() {
        try {
            Thread.currentThread().interrupt();

            var evidence = scenario.run(run, GatewayTarget.VULNERABLE, plan);

            assertThat(evidence.probes()).hasSize(2).allSatisfy(probe -> {
                assertThat(probe.requestId()).isNull();
                assertThat(probe.status()).isNull();
            });
            verify(steps, never()).execute(any(RunContext.class), any(StepRequest.class));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void missingLoginTokenLeavesEveryProbeUncaptured() {
        when(steps.execute(any(RunContext.class), any(StepRequest.class)))
                .thenReturn(new StepResponse(step("/api/v1/auth/login", 401), null, null));

        var evidence = scenario.run(run, GatewayTarget.VULNERABLE, plan);

        assertThat(evidence.probes()).hasSize(2).allSatisfy(probe -> {
            assertThat(probe.requestId()).isNull();
            assertThat(probe.issuedProductIds()).isNull();
        });
    }

    private List<StepRequest> captureRequests(int expected) {
        var captor = ArgumentCaptor.forClass(StepRequest.class);
        verify(steps, org.mockito.Mockito.times(expected))
                .execute(any(RunContext.class), captor.capture());
        return new ArrayList<>(captor.getAllValues());
    }

    private StepResponse loginResponse() {
        var body = codec.jsonMapper().readTree("{\"accessToken\":\"jwt-token\",\"tokenType\":\"Bearer\","
                + "\"expiresIn\":600}");
        return new StepResponse(step("/api/v1/auth/login", 200), body, null);
    }

    private StepResponse products(List<Long> ids) {
        var items = new StringBuilder("[");
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                items.append(',');
            }
            items.append("{\"id\":").append(ids.get(i))
                    .append(",\"name\":\"Product ").append(ids.get(i))
                    .append("\",\"description\":\"d\",\"price\":1000,\"currency\":\"RUB\"}");
        }
        items.append(']');
        return new StepResponse(step("/api/v1/products", 200),
                codec.jsonMapper().readTree(items.toString()), null);
    }

    private StepResult step(String route, Integer status) {
        return new StepResult(TRIAL, RUN, UUID.randomUUID(), GatewayTarget.VULNERABLE,
                route.startsWith("/api/v1/auth") ? "POST" : "GET", route, status,
                StepOutcome.RESPONSE, java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC), 1,
                null);
    }
}
