package lab.control.trial;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import lab.contracts.control.model.CaseResult.GatewayDecisionEnum;
import lab.contracts.runtime.model.GatewayDecision;
import lab.contracts.runtime.model.GatewayDecisionPage;
import lab.control.runner.GatewayTarget;
import lab.control.runner.StepOutcome;
import lab.control.runner.StepResult;
import org.junit.jupiter.api.Test;

import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.BLOCKED;
import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.FORWARDED;
import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.UNKNOWN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GatewayDecisionMapperTest {
    private final TrialEndpoints endpoints = mock(TrialEndpoints.class);
    private final UUID trial = UUID.randomUUID();
    private final UUID run = UUID.randomUUID();
    private final UUID instance = UUID.randomUUID();
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final GatewayDecision forwarded = new GatewayDecision(first, FORWARDED).shopStatus(401);
    private final GatewayDecision blocked = new GatewayDecision(second, BLOCKED).policyId("gateway.jwt")
            .kind(GatewayDecision.KindEnum.SECURITY).reason("TOKEN_EXPIRED");

    @Test
    void keepsOneOutcomePerRequestAcrossPagesAndDoesNotGuessForMixedCases() {
        when(endpoints.gatewayDecisions(run, 0)).thenReturn(page(0, 2, forwarded));
        when(endpoints.gatewayDecisions(run, 1)).thenReturn(page(1, 2, blocked));
        var snapshot = collect(first, second);
        assertThat(snapshot.complete()).isTrue();
        assertThat(snapshot.items()).containsExactly(forwarded, blocked);
        assertThat(snapshot.decisionFor(Set.of(first))).isEqualTo(GatewayDecisionEnum.FORWARDED);
        assertThat(snapshot.decisionFor(Set.of(second))).isEqualTo(GatewayDecisionEnum.BLOCKED);
        assertThat(snapshot.decisionFor(Set.of(first, second))).isEqualTo(GatewayDecisionEnum.UNKNOWN);
        assertThat(snapshot.decisionFor(Set.of())).isEqualTo(GatewayDecisionEnum.UNKNOWN);
    }

    @Test
    void aggregatesMatchingDecisionsOnlyWhenAllRequestsArePresent() {
        var another = new GatewayDecision(second, FORWARDED).shopStatus(401);
        when(endpoints.gatewayDecisions(run, 0)).thenReturn(page(0, 2, forwarded, another));
        var snapshot = collect(first, second);
        assertThat(snapshot.decisionFor(Set.of(first, second))).isEqualTo(GatewayDecisionEnum.FORWARDED);
        assertThat(snapshot.decisionFor(Set.of(first, UUID.randomUUID()))).isEqualTo(GatewayDecisionEnum.UNKNOWN);
    }

    @Test
    void duplicateAcrossPagesMakesThatRequestUnknownAndTheSnapshotIncomplete() {
        var conflicting = new GatewayDecision(first, BLOCKED).policyId("gateway.jwt")
                .kind(GatewayDecision.KindEnum.SECURITY).reason("TOKEN_EXPIRED");
        when(endpoints.gatewayDecisions(run, 0)).thenReturn(page(0, 2, forwarded));
        when(endpoints.gatewayDecisions(run, 1)).thenReturn(page(1, 2, conflicting));
        var snapshot = collect(first);
        assertThat(snapshot.complete()).isFalse();
        assertThat(snapshot.items()).containsExactly(new GatewayDecision(first, UNKNOWN));
        assertThat(snapshot.decisionFor(Set.of(first))).isEqualTo(GatewayDecisionEnum.UNKNOWN);
    }

    @Test
    void keepsOnlyVerifiedPagesWhenGatewayRestartsOrReadingFails() {
        when(endpoints.gatewayDecisions(run, 0)).thenReturn(page(0, 2, forwarded));
        when(endpoints.gatewayDecisions(run, 1)).thenReturn(page(1, 2, blocked).instanceId(UUID.randomUUID()))
                .thenReturn(page(1, 3, blocked)).thenReturn(page(1, 2))
                .thenThrow(new TrialEndpoints.CallFailed("HTTP 503", true));
        for (int i = 0; i < 4; i++) {
            var snapshot = collect(first, second);
            assertThat(snapshot.complete()).isFalse();
            assertThat(snapshot.items()).containsExactly(forwarded);
            assertThat(snapshot.decisionFor(Set.of(first))).isEqualTo(GatewayDecisionEnum.UNKNOWN);
        }
    }

    @Test
    void distinguishesEmptyRunFromUnavailableOrUnrelatedResults() {
        when(endpoints.gatewayDecisions(run, 0)).thenReturn(page(0, 0)).thenReturn(page(0, 0))
                .thenReturn(page(0, 1, blocked)).thenThrow(new TrialEndpoints.CallFailed("HTTP 404", false));
        var empty = collect();
        assertThat(empty.complete()).isTrue();
        assertThat(empty.items()).isEmpty();
        for (int i = 0; i < 3; i++) {
            var snapshot = collect(first);
            assertThat(snapshot.complete()).isFalse();
            assertThat(snapshot.items()).isNull();
        }
    }

    @Test
    void respectsExplicitDataLossEvenWhenAllExpectedIdsArePresent() {
        when(endpoints.gatewayDecisions(run, 0)).thenReturn(page(0, 1, forwarded).complete(false));
        var snapshot = collect(first);
        assertThat(snapshot.complete()).isFalse();
        assertThat(snapshot.items()).containsExactly(forwarded);
    }

    private GatewayDecisionPage page(int offset, int total, GatewayDecision... decisions) {
        return new GatewayDecisionPage(instance, offset, total, true, List.of(decisions));
    }

    private GatewayDecisionMapper.Snapshot collect(UUID... ids) {
        var saved = List.of(ids).stream().map(id -> new StepResult(trial, run, id, GatewayTarget.PROTECTED,
                "GET", "/api/v1/cart", 401, StepOutcome.RESPONSE, OffsetDateTime.now(), 1, null)).toList();
        return GatewayDecisionMapper.collect(endpoints, run, instance, ids.length, saved, Instant.MAX);
    }
}
