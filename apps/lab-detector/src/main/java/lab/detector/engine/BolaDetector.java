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

import lab.contracts.detector.model.Incident;
import lab.contracts.logging.SecretMasker;
import lab.detector.engine.AnalysisEngine.Observation;
import lab.detector.engine.BolaProperties.Resource;

/** All object routes support denial detection. Successful reads use the configured check. */
final class BolaDetector implements RuleFamily {
    private static final String RULESET_VERSION = "object-enumeration-v2";
    private static final int THRESHOLD = 3;
    private static final Duration WINDOW = Duration.ofSeconds(60);
    private static final Comparator<Access> ORDER = Comparator.comparing(Access::time)
            .thenComparingInt(Access::sequence).thenComparing(Access::requestId);
    private static final Comparator<Access> PREFERRED = Comparator.comparing(Access::shop).reversed()
            .thenComparing(ORDER);

    private final Map<String, Resource> resources;
    private final Map<UUID, Access> byRequest = new HashMap<>();

    BolaDetector(Map<String, Resource> resources) {
        this.resources = resources;
    }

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
        var object = ObjectPathResolver.resolve(payload.get("path").asString());
        if (object == null || (successful && !resources.containsKey(object.route()))) {
            return;
        }
        var user = payload.get("user");
        Long actor = shop && user != null && user.isIntegralNumber() ? user.asLong() : null;
        var key = new Key(payload.get("remote_addr").asString(), object.route(), successful);
        var access = new Access(key, object.id(), observation.requestId(), observation.time(),
                observation.sequence(), shop, actor);
        byRequest.merge(access.requestId(), access, BinaryOperator.minBy(PREFERRED));
    }

    @Override
    public List<Incident> incidents(UUID runId, OffsetDateTime detectedAt) {
        var incidents = new ArrayList<Incident>();
        Map<Key, List<Access>> groups = new LinkedHashMap<>();
        for (Access access : byRequest.values().stream().sorted(ORDER).toList()) {
            Key key = access.key();
            if (key.successful()) {
                Resource resource = resources.get(key.route());
                if (resource.checkSelfAccess() && access.actor() != null && access.actor() != access.id()) {
                    incidents.add(selfAccessIncident(runId, detectedAt, access));
                }
                if (!resource.checkSuccessfulEnumeration()) {
                    continue;
                }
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

    private static Incident selfAccessIncident(UUID runId, OffsetDateTime detectedAt, Access access) {
        Key key = access.key();
        UUID id = IncidentSupport.incidentId(RULESET_VERSION, runId, key.address(), access.requestId());
        String description = "BOLA-03. Возможный доступ к чужому объекту. IP %s, пользователь %d, GET %s, "
                + "запрошен объект %d, ответ 200. Раскрытие данных по access-логу не установлено.";
        return new Incident(id, detectedAt, Set.of(access.requestId()),
                description.formatted(key.address(), access.actor(), key.displayRoute(), access.id()))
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
        String rule = key.successful() ? "BOLA-02. Возможный успешный перебор объектов"
                : "BOLA-01. Возможный перебор объектов";
        String description = "%s. IP %s, GET %s, интервал %s–%s. "
                + "Запросов с последовательными ID и ответами %s — %d. Принадлежность объектов неизвестна.";
        return new Incident(id, detectedAt, requests, description.formatted(rule, key.address(),
                key.displayRoute(), first.time(), series.getLast().time(), key.successful() ? "200" : "403/404",
                requests.size())).family(Incident.FamilyEnum.BOLA);
    }

    private record Key(String address, String route, boolean successful) {
        String displayRoute() {
            // Keep the full grouping key even if the path exceeds the incident description limit.
            return route.length() > 200 ? "/…/{id}" : SecretMasker.mask(route);
        }
    }
    private record Access(Key key, long id, UUID requestId, Instant time, int sequence, boolean shop, Long actor) {}
}
