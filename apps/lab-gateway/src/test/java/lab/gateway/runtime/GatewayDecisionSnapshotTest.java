package lab.gateway.runtime;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import lab.contracts.runtime.model.GatewayDecision;
import lab.gateway.http.ShopRoute;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.BLOCKED;
import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.FORWARDED;
import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.UNKNOWN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayDecisionSnapshotTest {
    private final RuntimeStateManager runtime = new RuntimeStateManager(
            new GatewayRuntimeProperties("test", true, Duration.ofMillis(20)));
    private final UUID run = UUID.randomUUID();

    @BeforeEach
    void openRun() {
        runtime.prepare(run, new RuntimeStateManager.RunContext(ShopRoute.PROTECTED, Instant.EPOCH, Instant.MAX));
        runtime.open(run);
    }

    @Test
    void deliveryErrorKeepsDecisionsAndWaitsForAdmittedRequestsBeforeExposingSnapshot() {
        var admission = runtime.tryBegin(ShopRoute.PROTECTED);
        runtime.failed(run, "Delivery failed");
        var pending = runtime.close(run);
        assertThat(pending.status().state()).isEqualTo(RuntimeStateManager.State.ERROR);
        assertThat(pending.completed()).isFalse();
        assertThatThrownBy(() -> runtime.decisions(run, 10, 0)).isInstanceOf(RuntimeConflictException.class);
        var decision = new GatewayDecision(UUID.randomUUID(), BLOCKED)
                .policyId("gateway.jwt").kind(GatewayDecision.KindEnum.SECURITY).reason("TOKEN_EXPIRED");
        runtime.finish(admission, decision, _ -> {
            throw new AssertionError("Access log delivery already failed");
        });
        var closed = runtime.close(run);
        assertThat(closed.status().state()).isEqualTo(RuntimeStateManager.State.ERROR);
        assertThat(closed.completed()).isTrue();
        assertThat(runtime.decisions(run, 10, 0).getItems()).containsExactly(decision);
    }

    @Test
    void repeatedIdHasOneUnknownOutcomeAndMarksSnapshotIncomplete() {
        UUID id = UUID.randomUUID();
        finish(new GatewayDecision(id, FORWARDED).shopStatus(200));
        finish(new GatewayDecision(id, FORWARDED).shopStatus(404));
        assertThat(runtime.close(run).status().lastSequence()).isEqualTo(2);
        var page = runtime.decisions(run, 100, 0);
        assertThat(page.getComplete()).isFalse();
        assertThat(page.getItems()).containsExactly(new GatewayDecision(id, UNKNOWN));
    }

    @Test
    void overflowKeepsRecordedRequestsAndDoesNotInterruptAccessLogDelivery() {
        for (int i = 0; i < 10_001; i++) {
            finish(new GatewayDecision(new UUID(0, i), FORWARDED).shopStatus(200));
        }
        var status = runtime.close(run).status();
        assertThat(status.state()).isEqualTo(RuntimeStateManager.State.CLOSED);
        assertThat(status.lastSequence()).isEqualTo(10_001);
        var page = runtime.decisions(run, 100, 9_999);
        assertThat(page.getTotal()).isEqualTo(10_000);
        assertThat(page.getItems()).containsExactly(new GatewayDecision(new UUID(0, 9_999), FORWARDED).shopStatus(200));
        assertThat(page.getComplete()).isFalse();
    }

    private void finish(GatewayDecision decision) {
        runtime.finish(runtime.tryBegin(ShopRoute.PROTECTED), decision, _ -> runtime.delivered(run, 1));
    }
}
