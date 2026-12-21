package lab.detector;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import lab.contracts.detector.model.AnalysisStatus;
import lab.contracts.detector.model.Incident;
import lab.contracts.detector.model.LogBatch;
import lab.contracts.json.ContractJsonCodec;
import lab.detector.analysis.AnalysisService;
import lab.detector.analysis.FinishSpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.node.ObjectNode;

import static lab.detector.DetectorTestData.batch;
import static lab.detector.DetectorTestData.log;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = {
        "lab.detector.control-token=rules-control", "lab.detector.gateway-token=rules-gateway",
        "lab.detector.shop-token=rules-shop"
})
class BolaDetectionIntegrationTest extends AbstractDetectorDatabaseTest {
    @Autowired
    private AnalysisService analyses;
    @Autowired
    private ContractJsonCodec codec;

    @Test
    void unconfiguredRouteCombinesGatewayAndShopDenialsOnlyOnce() {
        UUID run = UUID.randomUUID();
        analyses.prepare(run);
        var first = read(1, "/documents/41").put("status", 404).put("time", "2026-11-16T10:00:01Z");
        var second = read(2, "/documents/42?view=full").put("status", 403).put("time", "2026-11-16T10:00:02Z");
        var third = read(3, "/documents/43").put("status", 404).put("time", "2026-11-16T10:00:03Z");
        analyses.ingest(run, codec.read(batch("GATEWAY", first, second, third), LogBatch.class));
        var shop = second.deepCopy().put("sequence", 1).put("user", 7).put("route", "/api/v1/documents/{docId}");
        analyses.ingest(run, codec.read(batch("SHOP", shop), LogBatch.class));
        analyses.finish(run, new FinishSpec(3, 1, Instant.now().plusSeconds(30)));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(analyses.get(run).getState()).isEqualTo(AnalysisStatus.StateEnum.COMPLETED));
        assertThat(analyses.incidents(run, 100, 0).getItems()).singleElement().satisfies(incident -> {
            assertThat(incident.getDescription()).contains("BOLA-01", "/api/v1/documents/{id}");
            assertThat(incident.getRequestIds()).containsExactly(new UUID(0, 1), new UUID(0, 2), new UUID(0, 3));
        });
    }

    @Test
    void gatewayDenialsKeepTheirFirstDetectionWhileShopConfirmsOneUser() {
        UUID run = UUID.randomUUID();
        analyses.prepare(run);
        var logs = new ObjectNode[] {
                read(1, "/orders/41").put("status", 404),
                read(2, "/orders/42").put("status", 403),
                read(3, "/orders/43").put("status", 404)
        };
        analyses.ingest(run, codec.read(batch("GATEWAY", logs), LogBatch.class));
        processed(run, 1);
        var preview = analyses.incidents(run, 100, 0).getItems().getFirst();
        analyses.finish(run, new FinishSpec(3, 3, Instant.now().plusSeconds(30)));
        for (int i = 0; i < logs.length; i++) {
            analyses.ingest(run, codec.read(batch("SHOP", logs[i].put("user", 7)), LogBatch.class));
            processed(run, i + 2);
            assertThat(analyses.incidents(run, 100, 0).getItems()).containsExactly(preview);
        }
        assertThat(analyses.get(run).getState()).isEqualTo(AnalysisStatus.StateEnum.COMPLETED);
    }

    @Test
    void gatewayOnlyDenialDoesNotInterruptConfirmedOrderEnumeration() {
        UUID run = UUID.randomUUID();
        analyses.prepare(run);
        var first = read(1, "/orders/41").put("status", 404).put("time", "2026-11-16T10:00:01Z");
        var unrelated = read(2, "/orders/90").put("status", 404).put("time", "2026-11-16T10:00:02Z");
        var second = read(3, "/orders/42").put("status", 403).put("time", "2026-11-16T10:00:03Z");
        var third = read(4, "/orders/43").put("status", 404).put("time", "2026-11-16T10:00:04Z");
        analyses.ingest(run, codec.read(batch("GATEWAY", first, unrelated, second, third), LogBatch.class));
        analyses.finish(run, new FinishSpec(4, 3, Instant.now().plusSeconds(30)));

        // Shop has its own sequence and no entry for the Gateway-only denial.
        analyses.ingest(run, codec.read(batch("SHOP", first.put("user", 7),
                second.put("sequence", 2).put("user", 7), third.put("sequence", 3).put("user", 7)), LogBatch.class));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(analyses.get(run).getState()).isEqualTo(AnalysisStatus.StateEnum.COMPLETED));

        assertThat(analyses.incidents(run, 100, 0).getItems()).singleElement().satisfies(incident ->
                assertThat(incident.getRequestIds()).containsExactly(new UUID(0, 1), new UUID(0, 3), new UUID(0, 4)));
    }

    @Test
    void shopRowsArrivingOneAtATimeKeepTheFirstConfirmedDetection() {
        UUID run = UUID.randomUUID();
        analyses.prepare(run);
        var logs = new ObjectNode[] {
                read(1, "/orders/41"), read(2, "/orders/42"), read(3, "/orders/43"),
                read(4, "/users/7"), read(5, "/users/8")
        };
        analyses.ingest(run, codec.read(batch("GATEWAY", logs), LogBatch.class));
        processed(run, 1);
        assertThat(analyses.incidents(run, 100, 0).getItems()).isEmpty();

        for (int i = 0; i < 3; i++) {
            analyses.ingest(run, codec.read(batch("SHOP", logs[i].put("user", 7)), LogBatch.class));
            processed(run, i + 2);
            assertThat(analyses.incidents(run, 100, 0).getItems()).hasSize(i < 2 ? 0 : 1);
        }
        var preview = analyses.incidents(run, 100, 0).getItems().getFirst();
        assertThat(preview.getDescription()).contains("BOLA-02");
        assertThat(preview.getRequestIds()).containsExactly(new UUID(0, 1), new UUID(0, 2), new UUID(0, 3));

        analyses.finish(run, new FinishSpec(5, 5, Instant.now().plusSeconds(30)));
        analyses.ingest(run, codec.read(batch("SHOP", logs[3].put("user", 7)), LogBatch.class));
        processed(run, 5);
        assertThat(analyses.incidents(run, 100, 0).getItems()).containsExactly(preview);
        analyses.ingest(run, codec.read(batch("SHOP", logs[4].put("user", 7)), LogBatch.class));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(analyses.get(run).getState()).isEqualTo(AnalysisStatus.StateEnum.COMPLETED));

        var incidents = analyses.incidents(run, 100, 0).getItems();
        assertThat(incidents).hasSize(2).contains(preview);
        assertThat(incidents).allMatch(incident -> incident.getFamily() == Incident.FamilyEnum.BOLA);
        assertThat(incidents).anySatisfy(incident -> {
            assertThat(incident.getDescription()).contains("BOLA-03");
            assertThat(incident.getRequestIds()).containsExactly(new UUID(0, 5));
        });
    }

    private void processed(UUID run, int revision) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(runtime.sql("SELECT processed_revision FROM detector.analysis_runs WHERE run_id = :run")
                        .param("run", run).query(Long.class).single()).isEqualTo((long) revision));
    }

    private static ObjectNode read(int sequence, String path) {
        return log(sequence, new UUID(0, sequence)).put("path", "/api/v1" + path);
    }
}
