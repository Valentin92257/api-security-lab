package lab.detector.engine;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.regex.Pattern;

import lab.contracts.detector.model.Incident;
import lab.detector.engine.AnalysisEngine.Observation;

/** Object access signals for BO-01 (orders) and BO-02 (profiles) in one run snapshot. */
final class BolaDetector implements RuleFamily {
    private static final String RULESET_VERSION = "object-enumeration-v1";
    private static final String ORDERS = "/api/v1/orders/{orderId}";
    private static final String USERS = "/api/v1/users/{userId}";
    private static final int THRESHOLD = 3;
    private static final Duration WINDOW = Duration.ofSeconds(60);
    private static final long MAX_OBJECT_ID = 9_007_199_254_740_991L;
    // Limit significant digits, not the number of leading zeros in the raw path.
    private static final Pattern PATH = Pattern.compile("/api/v1/(orders|users)/0*([1-9][0-9]{0,15})(?:\\?.*)?");
    private static final Comparator<Access> ORDER = Comparator.comparing(Access::time)
            .thenComparingInt(Access::sequence).thenComparing(Access::requestId);
    private static final Comparator<Access> PREFERRED = Comparator.comparing(Access::shop).reversed()
            .thenComparing(ORDER);

    private final Map<UUID, Access> byRequest = new HashMap<>();

    @Override
    public void accept(Observation observation) {
        var payload = observation.payload();
        if (!"GET".equals(payload.get("method").asString())) {
            return;
        }
        boolean shop = observation.producer().equals("SHOP");
        int status = payload.get("status").asInt();
        // Wait for Shop on successful reads. A denial may originate at Gateway alone.
        boolean successful = shop && status == 200;
        if (!successful && status != 403 && status != 404) {
            return;
        }
        var path = PATH.matcher(payload.get("path").asString());
        if (!path.matches()) {
            return;
        }
        long id = Long.parseLong(path.group(2));
        if (id > MAX_OBJECT_ID) {
            return;
        }
        String route = path.group(1).equals("orders") ? ORDERS : USERS;
        var user = payload.get("user");
        Long actor = shop && user != null && user.isIntegralNumber() ? user.asLong() : null;
        var key = new Key(payload.get("remote_addr").asString(), route, successful);
        var access = new Access(key, id, observation.requestId(), observation.time(), observation.sequence(), shop, actor);
        byRequest.merge(access.requestId(), access, BinaryOperator.minBy(PREFERRED));
    }

    @Override
    public List<Incident> incidents(UUID runId, OffsetDateTime detectedAt) {
        var incidents = new ArrayList<Incident>();
        Map<Key, List<Access>> groups = new LinkedHashMap<>();
        for (Access access : byRequest.values().stream().sorted(ORDER).toList()) {
            Key key = access.key();
            if (key.successful() && USERS.equals(key.route())) {
                if (access.actor() != null && access.actor() != access.id()) {
                    incidents.add(profileIncident(runId, detectedAt, access));
                }
                continue;
            }
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(access);
        }

        for (var accesses : groups.values()) {
            for (var series : findReaderSeries(accesses)) {
                incidents.add(seriesIncident(runId, detectedAt, series));
            }
        }
        return incidents;
    }

    private static List<List<Access>> findReaderSeries(List<Access> accesses) {
        Map<Long, List<Access>> byUser = new LinkedHashMap<>();
        for (Access access : accesses) {
            byUser.computeIfAbsent(access.actor(), ignored -> new ArrayList<>()).add(access);
        }

        var matches = new ArrayList<List<Access>>();
        for (var reader : byUser.values()) {
            matches.addAll(findSeries(reader));
        }

        // While Shop confirms a single reader, Gateway can still supply part of a series.
        // An IP-level match must never replace or duplicate a reader's own series.
        var unknown = byUser.get(null);
        if (byUser.size() != 2 || unknown == null || unknown.stream().anyMatch(Access::shop)) {
            return matches;
        }
        Set<UUID> matchedRequests = new HashSet<>();
        for (var series : matches) {
            series.forEach(access -> matchedRequests.add(access.requestId()));
        }
        for (var preview : findSeries(accesses)) {
            if (preview.stream().noneMatch(access -> matchedRequests.contains(access.requestId()))) {
                matches.add(preview);
            }
        }
        return matches;
    }

    private static List<List<Access>> findSeries(List<Access> accesses) {
        var series = new ArrayList<List<Access>>();
        int first = -1;
        int last = -1;
        for (int end = THRESHOLD - 1; end < accesses.size(); end++) {
            int start = end - THRESHOLD + 1;
            if (!consecutive(accesses, start, end)) {
                continue;
            }
            // Merge overlapping windows, keeping only the requests that contributed.
            if (start > last) {
                if (first >= 0) {
                    series.add(accesses.subList(first, last + 1));
                }
                first = start;
            }
            last = end;
        }
        if (first >= 0) {
            series.add(accesses.subList(first, last + 1));
        }
        return series;
    }

    private static boolean consecutive(List<Access> accesses, int start, int end) {
        Access first = accesses.get(start);
        if (accesses.get(end).time().isAfter(first.time().plus(WINDOW))) {
            return false;
        }
        long step = accesses.get(start + 1).id() - first.id();
        if (Math.abs(step) != 1) {
            return false;
        }
        for (int i = start + 2; i <= end; i++) {
            if (accesses.get(i).id() - accesses.get(i - 1).id() != step) {
                return false;
            }
        }
        return true;
    }

    private static Incident profileIncident(UUID runId, OffsetDateTime detectedAt, Access access) {
        Key key = access.key();
        UUID id = IncidentSupport.incidentId(RULESET_VERSION, runId, key.address(), access.requestId());
        String description = "BO-02. Возможная подмена ID профиля. IP %s, пользователь %d, GET %s, "
                + "запрошен профиль %d, ответ 200. Раскрытие данных по access-логу не установлено.";
        return new Incident(id, detectedAt, Set.of(access.requestId()),
                description.formatted(key.address(), access.actor(), key.route(), access.id()))
                .family(Incident.FamilyEnum.BOLA);
    }

    private static Incident seriesIncident(UUID runId, OffsetDateTime detectedAt, List<Access> series) {
        if (series.size() > IncidentSupport.MAX_EVIDENCE) {
            throw new IllegalStateException("Object enumeration incident evidence limit exceeded");
        }
        Access first = series.getFirst();
        Key key = first.key();
        UUID id = IncidentSupport.incidentId(RULESET_VERSION, runId, key.address(), first.requestId());
        var requests = new LinkedHashSet<UUID>();
        series.forEach(access -> requests.add(access.requestId()));
        // Order IDs and user IDs are unrelated. Even a 200 does not identify the owner.
        String scenario = ORDERS.equals(key.route()) ? "BO-01" : "BO-02";
        String rule = key.successful() ? "Возможная подмена ID заказа" : "BOLA-01. Возможный перебор объектов";
        String description = "%s (%s). IP %s, GET %s, интервал %s–%s. "
                + "Запросов с последовательными ID и ответами %s — %d. Принадлежность объектов неизвестна.";
        return new Incident(id, detectedAt, requests, description.formatted(rule, scenario, key.address(),
                key.route(), first.time(), series.getLast().time(), key.successful() ? "200" : "403/404",
                requests.size())).family(Incident.FamilyEnum.BOLA);
    }

    private record Key(String address, String route, boolean successful) {}
    private record Access(Key key, long id, UUID requestId, Instant time, int sequence, boolean shop, Long actor) {}
}
