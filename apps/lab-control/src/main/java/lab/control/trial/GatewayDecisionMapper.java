package lab.control.trial;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import lab.contracts.control.model.CaseResult.GatewayDecisionEnum;
import lab.contracts.runtime.model.GatewayDecision;
import lab.control.runner.StepResult;

/** Joins the closed Gateway snapshot to this run's saved attempts, independently of Detector. */
final class GatewayDecisionMapper {
    private GatewayDecisionMapper() {
    }

    static Snapshot collect(TrialEndpoints endpoints, UUID runId, UUID instanceId, Integer lastSequence,
                            List<StepResult> saved, Instant deadline) {
        Set<UUID> expected = saved.stream().map(StepResult::requestId).collect(Collectors.toSet());
        Map<UUID, GatewayDecision> decisions = new LinkedHashMap<>();
        int offset = 0;
        int total = -1;
        boolean complete = true;
        try {
            do {
                if (!Instant.now().isBefore(deadline)) {
                    return new Snapshot(decisions, "Истёк срок чтения решений Gateway");
                }
                var page = endpoints.gatewayDecisions(runId, offset);
                if (!instanceId.equals(page.getInstanceId())) {
                    return new Snapshot(decisions, "Gateway перезапустился при чтении решений");
                }
                if (total < 0) {
                    total = page.getTotal();
                }
                int count = page.getItems().size();
                if (page.getOffset() != offset || page.getTotal() != total || offset + count > total
                        || (count == 0 && offset < total)) {
                    return new Snapshot(decisions, "Некорректная страница решений Gateway");
                }
                complete &= page.getComplete();
                for (GatewayDecision decision : page.getItems()) {
                    UUID id = decision.getRequestId();
                    if (!expected.contains(id)) {
                        complete = false;
                    } else if (decisions.putIfAbsent(id, decision) != null) {
                        decisions.put(id, new GatewayDecision(id, GatewayDecision.DecisionEnum.UNKNOWN));
                        complete = false;
                    }
                }
                offset += count;
            } while (offset < total);
        } catch (TrialEndpoints.CallFailed failure) {
            return new Snapshot(decisions, "Не удалось получить решения Gateway");
        }
        // A terminal delivery error has no confirmed access-log boundary. The decision snapshot
        // is independently complete if it covers all and only this run's saved attempts.
        if (!complete || !decisions.keySet().equals(expected)
                || (lastSequence != null && decisions.size() != lastSequence)) {
            return new Snapshot(decisions, "Неполные или противоречивые решения Gateway");
        }
        return new Snapshot(decisions, null);
    }

    static GatewayDecisionEnum summarize(Set<UUID> requests, Map<UUID, GatewayDecision> byRequest, boolean complete) {
        if (!complete) {
            return GatewayDecisionEnum.UNKNOWN;
        }
        GatewayDecision.DecisionEnum result = null;
        for (UUID id : requests) {
            var item = byRequest.get(id);
            if (item == null || (result != null && item.getDecision() != result)) {
                return GatewayDecisionEnum.UNKNOWN;
            }
            result = item.getDecision();
        }
        return result == null ? GatewayDecisionEnum.UNKNOWN : GatewayDecisionEnum.valueOf(result.name());
    }

    record Snapshot(Map<UUID, GatewayDecision> byRequest, String error) {
        Snapshot {
            byRequest = Collections.unmodifiableMap(new LinkedHashMap<>(byRequest));
        }

        static Snapshot unavailable(String error) {
            return new Snapshot(Map.of(), error);
        }

        boolean complete() {
            return error == null;
        }

        List<GatewayDecision> items() {
            return !complete() && byRequest.isEmpty() ? null : List.copyOf(byRequest.values());
        }

        GatewayDecisionEnum decisionFor(Set<UUID> requests) {
            return summarize(requests, byRequest, complete());
        }
    }
}
