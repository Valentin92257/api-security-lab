package lab.detector.engine;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lab.contracts.detector.model.Incident;
import lab.detector.engine.AnalysisEngine.Observation;
import tools.jackson.databind.JsonNode;

/** Collects Shop authentication results and evaluates each IP address separately. */
final class CredentialStuffingDetector implements RuleFamily {
    private static final String LOGIN_ROUTE = "/api/v1/auth/login";
    private static final Comparator<LoginAttempt> ORDER = Comparator.comparing(LoginAttempt::time)
            .thenComparingInt(LoginAttempt::sequence).thenComparing(LoginAttempt::requestId);

    private final List<LoginAttempt> attempts = new ArrayList<>();

    @Override
    public void accept(Observation observation) {
        if (isLogin(observation)) {
            attempts.add(attempt(observation));
        }
    }

    @Override
    public List<Incident> incidents(UUID runId, OffsetDateTime detectedAt) {
        attempts.sort(ORDER);
        var seen = new HashSet<UUID>();
        Map<String, List<LoginAttempt>> byAddress = new LinkedHashMap<>();
        for (LoginAttempt attempt : attempts) {
            if (seen.add(attempt.requestId())) {
                byAddress.computeIfAbsent(attempt.address(), ignored -> new ArrayList<>()).add(attempt);
            }
        }

        var incidents = new ArrayList<Incident>();
        for (var entry : byAddress.entrySet()) {
            var episodes = new CredentialStuffingEpisodes(entry.getValue());
            CredentialStuffingRules.evaluate(entry.getValue(), episodes);
            incidents.addAll(episodes.incidents(runId, entry.getKey(), detectedAt));
        }
        return incidents;
    }

    private static boolean isLogin(Observation observation) {
        // Only Shop knows the authentication result.
        if (!observation.producer().equals("SHOP")) {
            return false;
        }
        JsonNode payload = observation.payload();
        if (!payload.get("method").asString().equals("POST")) {
            return false;
        }
        String route = nullableText(payload, "route");
        String path = payload.get("path").asString();
        int query = path.indexOf('?');
        String effectiveRoute = route != null ? route : query < 0 ? path : path.substring(0, query);
        int status = payload.get("status").asInt();
        // Only these outcomes contribute to the rules: invalid credentials (401),
        // success after a burst of failures (200, CS-03) and rate limiting (429, CS-05).
        return LOGIN_ROUTE.equals(effectiveRoute) && (status == 200 || status == 401 || status == 429);
    }

    private static LoginAttempt attempt(Observation observation) {
        JsonNode payload = observation.payload();
        return new LoginAttempt(observation.sequence(), observation.requestId(), observation.time(),
                payload.get("remote_addr").asString(), payload.get("status").asInt(),
                nullableText(payload, "req_hash"));
    }

    private static String nullableText(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    record LoginAttempt(int sequence, UUID requestId, Instant time, String address, int status, String hash) {
    }
}
