package lab.detector;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import lab.contracts.detector.model.Incident;
import lab.contracts.json.ContractJsonCodec;
import lab.detector.engine.AnalysisEngine.Observation;
import lab.detector.engine.RuleBasedAnalysisEngine;
import lab.detector.engine.TestAnalysisEngines;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ObjectNode;

import static lab.detector.DetectorTestData.log;
import static org.assertj.core.api.Assertions.assertThat;

class BolaDetectorTest {
    private static final UUID RUN = UUID.randomUUID();
    private static final Instant START = Instant.parse("2026-11-16T10:00:00Z");
    private static final String ORDERS = "/api/v1/orders/";
    private static final String USERS = "/api/v1/users/";
    private final RuleBasedAnalysisEngine engine = TestAnalysisEngines.create(Clock.fixed(START, ZoneOffset.UTC));

    @Test
    void unknownRoutesDetectOnlyDenialsAndKeepParentIdsSeparate() {
        String path = "/api/v2/accounts/5/documents/";
        var first = deniedAs(7, 1, path + "41", 403);
        var second = deniedAs(7, 2, path + "42", 404);
        var other = deniedAs(7, 3, "/api/v2/accounts/6/documents/43", 404);
        var third = deniedAs(7, 4, path + "043?view=full", 404);

        assertThat(analyze(first, second, other)).isEmpty();
        assertThat(analyze(first, second, other, third)).singleElement().satisfies(incident -> {
            assertThat(incident.getDescription()).contains("BOLA-01", path + "{id}").doesNotContain("view=full");
            assertThat(incident.getRequestIds()).containsExactly(first.requestId(), second.requestId(), third.requestId());
        });
        assertThat(analyze(readAs(7, 1, path + "41", 0), readAs(7, 2, path + "42", 1),
                readAs(7, 3, path + "43", 2))).isEmpty();
    }

    @Test
    void longRoutesRemainDistinctAndFitTheIncidentContract() {
        String prefix = "/" + "a".repeat(8000);
        var first = deniedAs(7, 1, prefix + "/files/1", 403);
        var second = deniedAs(7, 2, prefix + "/files/2", 404);
        var other = deniedAs(7, 3, prefix + "/accounts/3", 404);
        assertThat(analyze(first, second, other)).isEmpty();
        var incident = analyze(first, second, deniedAs(7, 4, prefix + "/files/3", 404)).getFirst();
        new ContractJsonCodec().validate(incident);
    }

    @Test
    void bo01DetectsSuccessfulOrderEnumerationWithoutInferringOwnership() {
        var first = readAs(7, 1, ORDERS + "41", 0);
        var second = readAs(7, 2, ORDERS + "42", 30);
        var third = readAs(7, 3, ORDERS + "43?view=full", 60);
        var otherOrder = readAs(7, 4, ORDERS + "9", 61);
        var missing = order(5, 95, 404, 62);

        assertThat(analyze(first)).isEmpty();
        assertThat(analyze(first, second)).isEmpty();
        var incidents = analyze(third, second, first, otherOrder, missing);
        assertThat(incidents).hasSize(1);
        var incident = incidents.getFirst();
        assertThat(incident.getFamily()).isEqualTo(Incident.FamilyEnum.BOLA);
        assertThat(incident.getRequestIds()).containsExactly(first.requestId(), second.requestId(), third.requestId());
        assertThat(incident.getDescription()).contains("BOLA-02", "200", "Принадлежность объектов неизвестна");
        new ContractJsonCodec().validate(incident);
    }

    @Test
    void bo01DoesNotMixUsersBehindOneIpOrExtendTheWindow() {
        var first = readAs(7, 1, ORDERS + "41", 0);
        var second = readAs(7, 2, ORDERS + "42", 30);
        assertThat(analyze(first, second, readAs(8, 3, ORDERS + "43", 60))).isEmpty();
        assertThat(analyze(first, second, readAs(7, 3, ORDERS + "43", 61))).isEmpty();
        assertThat(analyze(first, second, readAs(7, 3, ORDERS + "42", 60))).isEmpty();
    }

    @Test
    void bo01WaitsForShopBeforeCountingSuccessfulOrders() {
        var logs = new ArrayList<Observation>();
        for (int i = 1; i <= 3; i++) {
            logs.add(observation("GATEWAY", i, ORDERS + i, 200, START));
        }
        assertThat(engine.analyze(RUN, logs.stream())).isEmpty();
        logs.add(readAs(7, 1, ORDERS + "1", 0));
        logs.add(readAs(7, 2, ORDERS + "2", 1));
        assertThat(engine.analyze(RUN, logs.stream())).isEmpty();
        logs.add(readAs(7, 3, ORDERS + "3", 2));
        assertThat(engine.analyze(RUN, logs.stream())).hasSize(1);
    }

    @Test
    void paddedIdsUseTheirNumericValueForOrdersAndProfiles() {
        String zeros = "0".repeat(32);
        assertThat(analyze(readAs(7, 1, USERS + zeros + "7", 0))).isEmpty();
        assertThat(analyze(readAs(7, 1, USERS + zeros + "8?view=full", 0))).hasSize(1);
        assertThat(analyze(order(1, 41, 404, 0), observation("SHOP", 2, ORDERS + zeros + "42", 403, START),
                order(3, 43, 404, 2))).hasSize(1);
    }

    @Test
    void rejectsInvalidIdsWithoutFailingTheSnapshot() {
        String zeros = "0".repeat(32);
        var valid = readAs(7, 1, USERS + zeros + "9007199254740991", 0);
        var incidents = analyze(valid, readAs(7, 2, USERS + zeros, 1),
                readAs(7, 3, USERS + zeros + "9007199254740992", 2),
                readAs(7, 4, USERS + "9".repeat(8000), 3));
        assertThat(incidents).singleElement().satisfies(incident ->
                assertThat(incident.getRequestIds()).containsExactly(valid.requestId()));
    }

    @ParameterizedTest
    @ValueSource(strings = {ORDERS, USERS})
    void deniedReadsAreSeparatedByConfirmedUserEvenBehindOneIp(String route) {
        var first = deniedAs(7, 1, route + "41", 403);
        var second = deniedAs(8, 2, route + "42", 404);
        var third = deniedAs(9, 3, route + "43", 404);
        assertThat(analyze(first, second, third)).isEmpty();

        var fourth = deniedAs(7, 4, route + "42", 404);
        var fifth = deniedAs(7, 5, route + "43", 403);
        assertThat(analyze(first, second, third, fourth, fifth)).singleElement().satisfies(incident ->
                assertThat(incident.getRequestIds()).containsExactly(first.requestId(), fourth.requestId(), fifth.requestId()));
    }

    @Test
    void gatewayPreviewDoesNotDuplicateOrExtendAConfirmedProfileSeries() {
        var first = deniedAs(7, 1, USERS + "41", 403);
        var second = deniedAs(7, 2, USERS + "42", 404);
        var third = deniedAs(7, 3, USERS + "43", 403);
        var gateway = observation("GATEWAY", 4, USERS + "44", 404, START.plusSeconds(4));

        assertThat(analyze(first, second, third, gateway)).singleElement().satisfies(incident ->
                assertThat(incident.getRequestIds()).containsExactly(first.requestId(), second.requestId(), third.requestId()));
    }

    @Test
    void separateGatewayPreviewSurvivesAlongsideAConfirmedSeries() {
        var incidents = analyze(deniedAs(7, 1, ORDERS + "41", 404),
                deniedAs(7, 2, ORDERS + "42", 403), deniedAs(7, 3, ORDERS + "43", 404),
                deniedAs(7, 4, ORDERS + "81", 404),
                observation("GATEWAY", 5, ORDERS + "82", 404, START.plusSeconds(5)),
                observation("GATEWAY", 6, ORDERS + "83", 403, START.plusSeconds(6)));

        assertThat(incidents).hasSize(2);
        assertThat(incidents.getFirst().getRequestIds()).containsExactly(new UUID(0, 1), new UUID(0, 2), new UUID(0, 3));
        assertThat(incidents.getLast().getRequestIds()).containsExactly(new UUID(0, 4), new UUID(0, 5), new UUID(0, 6));
    }

    @Test
    void mixedShopIdentitiesInvalidateTheGatewayPreview() {
        var logs = new ArrayList<Observation>();
        for (int i = 1; i <= 3; i++) {
            logs.add(observation("GATEWAY", i, ORDERS + i, 404, START.plusSeconds(i)));
        }
        assertThat(engine.analyze(RUN, logs.stream())).hasSize(1);
        logs.add(deniedAs(7, 1, ORDERS + "1", 404));
        assertThat(engine.analyze(RUN, logs.stream())).hasSize(1);
        logs.add(deniedAs(8, 2, ORDERS + "2", 404));
        assertThat(engine.analyze(RUN, logs.stream())).isEmpty();
        logs.add(deniedAs(7, 3, ORDERS + "3", 404));
        assertThat(engine.analyze(RUN, logs.stream())).isEmpty();
    }

    @Test
    void anonymousShopDenialsStaySeparateFromAuthenticatedOnes() {
        assertThat(analyze(deniedAs(7, 1, ORDERS + "41", 403), order(2, 42, 404, 2),
                deniedAs(7, 3, ORDERS + "43", 404))).isEmpty();
    }

    @Test
    void bo02UsesOnlyTheAuthenticatedShopUserAndKeepsOneRequestForBothProducers() {
        var own = readAs(7, 1, USERS + "7", 0);
        var other = readAs(7, 2, USERS + "8?view=full", 1);
        var gateway = observation("GATEWAY", 2, USERS + "8?view=full", 200, START);
        var missing = observation("SHOP", 3, USERS + "99", 404, START.plusSeconds(2));
        ((ObjectNode) missing.payload()).put("user", 7);
        var unknown = observation("SHOP", 4, USERS + "8", 200, START.plusSeconds(3));

        assertThat(analyze(own, gateway, missing, unknown)).isEmpty();
        var incidents = analyze(own, gateway, other, missing, unknown);
        assertThat(incidents).hasSize(1);
        var incident = incidents.getFirst();
        assertThat(incident.getFamily()).isEqualTo(Incident.FamilyEnum.BOLA);
        assertThat(incident.getRequestIds()).containsExactly(other.requestId());
        assertThat(incident.getDescription()).contains("BOLA-03", "пользователь 7", "объект 8", "ответ 200");
        assertThat(analyze(other, gateway)).isEqualTo(incidents);
        new ContractJsonCodec().validate(incident);
    }

    @Test
    void bo02IgnoresUnverifiedIdentitiesAndUnrelatedRoutes() {
        var gateway = observation("GATEWAY", 1, USERS + "8", 200, START);
        ((ObjectNode) gateway.payload()).put("user", 7);
        assertThat(analyze(gateway, readAs(7, 2, USERS + "8/details", 0),
                readAs(7, 3, USERS + "0", 0), readAs(7, 4, USERS + "7?userId=8", 0))).isEmpty();
    }

    @Test
    void requiresThreeDistinctRequestsWithinSixtySecondsInclusive() {
        var first = order(1, 41, 404, 0);
        var second = order(2, 42, 403, 30);
        var third = order(3, 43, 404, 60);

        assertThat(analyze(first)).isEmpty();
        assertThat(analyze(first, second)).isEmpty();
        var incidents = analyze(third, first, second);
        assertThat(incidents).hasSize(1);
        var incident = incidents.getFirst();
        assertThat(incident.getFamily()).isEqualTo(Incident.FamilyEnum.BOLA);
        assertThat(incident.getRequestIds()).containsExactly(first.requestId(), second.requestId(), third.requestId());
        assertThat(incident.getDescription()).contains("BOLA-01", "/api/v1/orders/{id}",
                "Принадлежность объектов неизвестна");
        new ContractJsonCodec().validate(incident);

        var late = observation("SHOP", 3, ORDERS + 43, 404, START.plusSeconds(60).plusNanos(1));
        assertThat(analyze(first, second, late)).isEmpty();
    }

    @Test
    void gatewayAndShopShareOneRequestAndLateDeliveryDoesNotChangeTheResult() {
        var logs = new ArrayList<Observation>();
        for (int i = 1; i <= 3; i++) {
            logs.add(observation("GATEWAY", i, ORDERS + i, 404, START));
            logs.add(order(i, i, 404, 0));
            if (i == 2) {
                assertThat(engine.analyze(RUN, logs.stream())).isEmpty();
            }
        }
        var result = engine.analyze(RUN, logs.stream());
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().getRequestIds()).containsExactly(new UUID(0, 1), new UUID(0, 2), new UUID(0, 3));
        Collections.reverse(logs);
        assertThat(engine.analyze(RUN, logs.stream())).isEqualTo(result);
    }

    @Test
    void mergesOverlappingWindowsAndExcludesUnrelatedRequests() {
        var earlier = order(1, 10, 404, 0);
        var series = List.of(order(2, 11, 403, 70), order(3, 12, 403, 90),
                order(4, 13, 403, 110), order(5, 14, 403, 130));
        var logs = new ArrayList<>(series);
        logs.add(earlier);
        logs.add(order(6, 90, 404, 131));
        var incidents = engine.analyze(RUN, logs.stream());
        assertThat(incidents).hasSize(1);
        assertThat(incidents.getFirst().getRequestIds()).containsExactlyElementsOf(
                series.stream().map(Observation::requestId).toList());
    }

    @Test
    void keepsSeparateSeriesOnTheSameRoute() {
        var incidents = analyze(order(1, 21, 404, 0), order(2, 22, 404, 1), order(3, 23, 404, 2),
                order(4, 24, 404, 100), order(5, 25, 404, 101), order(6, 26, 404, 102));
        assertThat(incidents).hasSize(2);
        assertThat(incidents.getFirst().getRequestIds()).containsExactly(new UUID(0, 1), new UUID(0, 2), new UUID(0, 3));
        assertThat(incidents.getLast().getRequestIds()).containsExactly(new UUID(0, 4), new UUID(0, 5), new UUID(0, 6));
    }

    @Test
    void recognizesDescendingProfileIdsFromGatewayWithoutRouteAndIgnoresQuery() {
        var incidents = analyze(observation("GATEWAY", 1, USERS + "13?x=3", 404, START),
                observation("GATEWAY", 2, USERS + "12?x=4", 403, START),
                observation("GATEWAY", 3, USERS + "11?x=5", 404, START));
        assertThat(incidents).hasSize(1);
        assertThat(incidents.getFirst().getDescription()).contains("BOLA-01", "/api/v1/users/{id}");
    }

    @ParameterizedTest
    @ValueSource(strings = {USERS + "3", ORDERS + "2", ORDERS + "4", ORDERS + "1",
            ORDERS + "3/details", ORDERS + "999999999999999999999", ORDERS + "abc?id=3"})
    void rejectsDifferentRoutesRepeatedSkippedOrInvalidIds(String path) {
        assertThat(analyze(order(1, 1, 404, 0), order(2, 2, 404, 1),
                observation("SHOP", 3, path, 404, START.plusSeconds(2)))).isEmpty();
    }

    @Test
    void doesNotMixAddressesMethodsOrSuccessfulReads() {
        var first = order(1, 1, 404, 0);
        var second = order(2, 2, 403, 1);
        assertThat(analyze(first, second, order(3, 3, 200, 2))).isEmpty();
        var anotherAddress = order(3, 3, 404, 2);
        ((ObjectNode) anotherAddress.payload()).put("remote_addr", "192.0.2.2");
        assertThat(analyze(first, second, anotherAddress)).isEmpty();
        var post = order(3, 3, 404, 2);
        ((ObjectNode) post.payload()).put("method", "POST");
        assertThat(analyze(first, second, post)).isEmpty();
    }

    private List<Incident> analyze(Observation... logs) {
        return engine.analyze(RUN, Stream.of(logs));
    }

    private Observation readAs(long user, int sequence, String path, int seconds) {
        var access = observation("SHOP", sequence, path, 200, START.plusSeconds(seconds));
        ((ObjectNode) access.payload()).put("user", user);
        return access;
    }

    private Observation deniedAs(long user, int sequence, String path, int status) {
        var access = observation("SHOP", sequence, path, status, START.plusSeconds(sequence));
        ((ObjectNode) access.payload()).put("user", user);
        return access;
    }

    private Observation order(int sequence, int id, int status, int seconds) {
        var access = observation("SHOP", sequence, ORDERS + id, status, START.plusSeconds(seconds));
        ((ObjectNode) access.payload()).put("route", ORDERS + "{orderId}");
        return access;
    }

    private Observation observation(String producer, int sequence, String path, int status, Instant time) {
        UUID requestId = new UUID(0, sequence);
        var payload = log(sequence, requestId).put("path", path).put("status", status).put("time", time.toString());
        return new Observation(producer, sequence, requestId, time, payload);
    }
}
