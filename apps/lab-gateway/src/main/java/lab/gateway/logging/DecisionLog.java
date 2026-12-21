package lab.gateway.logging;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import lab.contracts.runtime.model.GatewayDecision;
import lab.contracts.runtime.model.GatewayDecision.KindEnum;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.BLOCKED;
import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.FORWARDED;
import static lab.contracts.runtime.model.GatewayDecision.DecisionEnum.UNKNOWN;

public final class DecisionLog {
    private static final Logger LOG = LoggerFactory.getLogger("lab.decision");
    private static final JsonMapper JSON = new JsonMapper();
    private static final Pattern POLICY_ID = Pattern.compile("[a-z][a-z0-9._-]{0,95}");
    private static final Pattern REASON = Pattern.compile("[A-Z][A-Z0-9_]{0,95}");

    private final UUID requestId;
    private GatewayDecision result;

    public DecisionLog(String requestId) {
        this.requestId = UUID.fromString(requestId);
        if (!this.requestId.toString().equalsIgnoreCase(requestId)) {
            throw new IllegalArgumentException("requestId must be a full UUID");
        }
    }

    public void record(String policyId, KindEnum kind, Decision decision, String reason) {
        if (policyId == null || !POLICY_ID.matcher(policyId).matches()) {
            throw new IllegalArgumentException("policyId must be a stable policy identifier");
        }
        if (reason == null || !REASON.matcher(reason).matches()) {
            throw new IllegalArgumentException("reason must be a fixed reason code");
        }
        Objects.requireNonNull(kind);
        Objects.requireNonNull(decision);
        LOG.info(JSON.writeValueAsString(new Entry(1, "policy_decision", Instant.now().toString(),
                "lab-gateway", requestId, requestId, policyId, kind, decision, reason)));
        if (decision == Decision.BLOCK) {
            result = new GatewayDecision(requestId, BLOCKED).policyId(policyId).kind(kind).reason(reason);
        }
    }

    public void shopResponded(int status) {
        result = new GatewayDecision(requestId, FORWARDED).shopStatus(status);
    }

    public GatewayDecision result() {
        return result != null ? result : new GatewayDecision(requestId, UNKNOWN);
    }

    public enum Decision { ALLOW, BLOCK }

    private record Entry(int schemaVersion, String event, String time, String service,
                         UUID requestId, UUID trace_id, String policyId, KindEnum kind,
                         Decision decision, String reason) {
    }
}
