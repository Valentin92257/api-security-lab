package lab.contracts.json;

import lab.contracts.control.model.CreateTrialRequest;
import lab.contracts.control.model.IncidentAssessment;
import lab.contracts.common.model.Problem;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.Trial;
import lab.contracts.control.model.StepPage;
import lab.contracts.control.model.TrialReport;
import lab.contracts.detector.model.AccessLog;
import lab.contracts.detector.model.AnalysisStatus;
import lab.contracts.detector.model.FinishAnalysisRequest;
import lab.contracts.detector.model.Incident;
import lab.contracts.detector.model.LogBatch;
import lab.contracts.runtime.model.GatewayDecision;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContractJsonCodecTest {

    private final ContractJsonCodec codec = new ContractJsonCodec();

    private static Path examplesDir() {
        Path local = Path.of("contracts", "examples");
        if (Files.isDirectory(local)) {
            return local;
        }
        return Path.of("..", "..", "contracts", "examples");
    }

    @Test
    void deserializesAndValidatesAllRepositoryContractExamples() throws Exception {
        Path dir = examplesDir();

        String startTrialJson = Files.readString(dir.resolve("start-trial.json"));
        CreateTrialRequest startTrial = codec.read(startTrialJson, CreateTrialRequest.class);
        assertThat(startTrial.getFamilies()).hasSize(2);
        assertThat(startTrial.getSeed()).isEqualTo(42);
        assertThat(startTrial.getName()).isEqualTo("Проверка перед релизом");
        assertThat(startTrial.getBusinessTimeBase()).isNotNull();
        assertThat(codec.read(codec.writeAsString(startTrial), CreateTrialRequest.class)).isEqualTo(startTrial);

        String reportJson = Files.readString(dir.resolve("report.json"));
        TrialReport report = codec.read(reportJson, TrialReport.class);
        assertThat(report.getTrialId()).isEqualTo(UUID.fromString("00000000-0000-4000-8000-000000000030"));
        assertThat(report.getRuns()).hasSize(2);
        assertThat(report.getRuns()).allSatisfy(run -> {
            assertThat(run.getGatewayDecisionsComplete()).isTrue();
            assertThat(run.getGatewayDecisions()).singleElement().satisfies(decision -> {
                assertThat(run.getCases().getFirst().getRequestIds()).containsExactly(decision.getRequestId());
                assertThat(decision.getDecision()).isEqualTo(GatewayDecision.DecisionEnum.FORWARDED);
                assertThat(decision.getShopStatus()).isIn(200, 404);
            });
        });
        assertThat(codec.read(codec.writeAsString(report), TrialReport.class)).isEqualTo(report);

        Trial trial = codec.read(Files.readString(dir.resolve("trial.json")), Trial.class);
        assertThat(trial.getRuns()).hasSize(2);
        assertThat(trial.getRuns().get(1).getFinishedSteps()).isEqualTo(6);
        assertThat(codec.read(codec.writeAsString(trial), Trial.class)).isEqualTo(trial);

        StepPage steps = codec.read(Files.readString(dir.resolve("steps-page.json")), StepPage.class);
        assertThat(steps.getItems()).hasSize(2);
        assertThat(steps.getItems().get(1).getStatus()).isNull();
        assertThat(codec.read(codec.writeAsString(steps), StepPage.class)).isEqualTo(steps);

        String incidentJson = Files.readString(dir.resolve("incident.json"));
        Incident incident = codec.read(incidentJson, Incident.class);
        assertThat(incident.getIncidentId()).isEqualTo(UUID.fromString("00000000-0000-4000-8000-000000000200"));
        assertThat(incident.getFamily()).isNull();
        assertThat(incident.getRequestIds()).hasSize(2);
        assertThat(codec.read(codec.writeAsString(incident), Incident.class)).isEqualTo(incident);

        String finishJson = Files.readString(dir.resolve("finish-analysis.json"));
        FinishAnalysisRequest finish = codec.read(finishJson, FinishAnalysisRequest.class);
        assertThat(finish.getGatewayLastSequence()).isEqualTo(2);
        assertThat(finish.getShopLastSequence()).isEqualTo(2);
        assertThat(codec.read(codec.writeAsString(finish), FinishAnalysisRequest.class)).isEqualTo(finish);

        String logBatchJson = Files.readString(dir.resolve("log-batch.json"));
        LogBatch logBatch = codec.read(logBatchJson, LogBatch.class);
        assertThat(logBatch.getProducer()).isEqualTo(LogBatch.ProducerEnum.SHOP);
        assertThat(logBatch.getEntries()).hasSize(2);
        assertThat(codec.read(codec.writeAsString(logBatch), LogBatch.class)).isEqualTo(logBatch);
    }

    @Test
    void readsTypedContractsFromBytesAndStreams() throws Exception {
        var request = new CreateTrialRequest(Set.of(CreateTrialRequest.FamiliesEnum.BOLA)).seed(42);
        byte[] bytes = codec.writeAsBytes(request);

        assertThat(codec.read(bytes, CreateTrialRequest.class)).isEqualTo(request);
        assertThat(codec.read(new ByteArrayInputStream(bytes), CreateTrialRequest.class)).isEqualTo(request);
    }

    @Test
    void acceptsIntegralSeedInDecimalAndExponentNotationWithoutRounding() {
        for (String notation : List.of("1.0", "1e2", "2147483647.0")) {
            int expected = new java.math.BigDecimal(notation).intValueExact();
            CreateTrialRequest request = codec.read(
                    "{\"families\":[\"BOLA\"],\"seed\":" + notation + "}", CreateTrialRequest.class);
            assertThat(request.getSeed()).isEqualTo(expected);
        }
        assertThatThrownBy(() -> codec.read(
                "{\"families\":[\"BOLA\"],\"seed\":1.000000000000000001}", CreateTrialRequest.class))
                .isInstanceOf(ContractValidationException.class);
    }

    @Test
    void rejectsUnknownPropertiesAndDuplicateKeysInTrialRequest() {
        String unknownFieldJson = """
                {
                  "families": ["BOLA"],
                  "seed": 42,
                  "extraField": true
                }
                """;
        assertThatThrownBy(() -> codec.read(unknownFieldJson, CreateTrialRequest.class))
                .isInstanceOf(ContractValidationException.class);

        String duplicateKeyJson = """
                {
                  "families": ["BOLA"],
                  "seed": 42,
                  "seed": 43
                }
                """;
        assertThatThrownBy(() -> codec.read(duplicateKeyJson, CreateTrialRequest.class))
                .isInstanceOf(ContractValidationException.class);
    }

    @Test
    void rejectsDuplicateItemsInUniqueArraysAndInvalidScalarTypes() {
        String duplicateFamiliesJson = """
                {
                  "families": ["BOLA", "BOLA"],
                  "seed": 42
                }
                """;
        assertThatThrownBy(() -> codec.read(duplicateFamiliesJson, CreateTrialRequest.class))
                .isInstanceOf(ContractValidationException.class)
                .hasMessageContaining("unique items");

        String stringSeedJson = """
                {
                  "families": ["BOLA"],
                  "seed": "42"
                }
                """;
        assertThatThrownBy(() -> codec.read(stringSeedJson, CreateTrialRequest.class))
                .isInstanceOf(ContractValidationException.class);

        String floatSeedJson = """
                {
                  "families": ["BOLA"],
                  "seed": 42.5
                }
                """;
        assertThatThrownBy(() -> codec.read(floatSeedJson, CreateTrialRequest.class))
                .isInstanceOf(ContractValidationException.class);
    }

    @Test
    void rejectsInvalidNullableFamilyEnumAndDuplicateRequestIdsInIncident() {
        String invalidFamilyJson = """
                {
                  "incidentId": "00000000-0000-4000-8000-000000000200",
                  "family": "UNKNOWN_ATTACK",
                  "detectedAt": "2026-10-23T12:00:00Z",
                  "requestIds": ["00000000-0000-4000-8000-000000000010"],
                  "description": "Подозрительный запрос"
                }
                """;
        assertThatThrownBy(() -> codec.read(invalidFamilyJson, Incident.class))
                .isInstanceOf(ContractValidationException.class)
                .hasMessageContaining("family");

        String duplicateRequestIdsJson = """
                {
                  "incidentId": "00000000-0000-4000-8000-000000000200",
                  "family": null,
                  "detectedAt": "2026-10-23T12:00:00Z",
                  "requestIds": [
                    "00000000-0000-4000-8000-000000000010",
                    "00000000-0000-4000-8000-000000000010"
                  ],
                  "description": "Подозрительный запрос"
                }
                """;
        assertThatThrownBy(() -> codec.read(duplicateRequestIdsJson, Incident.class))
                .isInstanceOf(ContractValidationException.class)
                .hasMessageContaining("unique items");
    }

    @Test
    void usesSingleSharedIncidentModelInIncidentAssessment() {
        var incident = new Incident(
                UUID.fromString("00000000-0000-4000-8000-000000000200"),
                OffsetDateTime.parse("2026-10-23T12:00:00Z"),
                Set.of(UUID.fromString("00000000-0000-4000-8000-000000000010")),
                "BOLA attempt"
        ).family(Incident.FamilyEnum.BOLA);

        var assessment = new lab.contracts.control.model.IncidentAssessment(
                incident,
                lab.contracts.control.model.IncidentAssessment.VerdictEnum.TRUE_POSITIVE,
                Set.of("BO-01-episode"),
                "Confirmed BOLA attempt"
        );
        String json = codec.writeAsString(assessment);
        var restored = codec.read(json, IncidentAssessment.class);
        assertThat(restored.getIncident()).isEqualTo(incident);
    }

    @Test
    void requiresBothGatewayFieldsAndDistinguishesUnavailableFromEmpty() {
        var report = new RunReport(UUID.randomUUID(), RunReport.ModeEnum.PROTECTED,
                RunReport.StateEnum.INCONCLUSIVE, List.of(), null, null, false);
        var unavailable = codec.jsonMapper().readTree(codec.writeAsString(report));
        assertThat(unavailable.get("gatewayDecisions").isNull()).isTrue();
        assertThat(unavailable.get("gatewayDecisionsComplete").asBoolean()).isFalse();
        for (String key : List.of("gatewayDecisions", "gatewayDecisionsComplete")) {
            var partial = (tools.jackson.databind.node.ObjectNode) unavailable.deepCopy();
            partial.remove(key);
            assertThatThrownBy(() -> codec.read(partial.toString(), RunReport.class))
                    .isInstanceOf(ContractValidationException.class).hasMessageContaining(key);
        }
        report.gatewayDecisionsComplete(true).gatewayDecisions(List.of());
        assertThat(codec.read(codec.writeAsString(report), RunReport.class).getGatewayDecisions()).isEmpty();
    }

    @Test
    void onlySerializesFieldsOfTheFinalGatewayDecision() {
        UUID id = UUID.randomUUID();
        var forwarded = new GatewayDecision(id, GatewayDecision.DecisionEnum.FORWARDED).shopStatus(401);
        var blocked = new GatewayDecision(id, GatewayDecision.DecisionEnum.BLOCKED)
                .policyId("gateway.request-size").kind(GatewayDecision.KindEnum.TECHNICAL).reason("REQUEST_LIMIT_EXCEEDED");
        var unknown = new GatewayDecision(id, GatewayDecision.DecisionEnum.UNKNOWN);
        for (var item : List.of(forwarded, blocked, unknown)) {
            assertThat(codec.read(codec.writeAsString(item), GatewayDecision.class)).isEqualTo(item);
        }
        assertThat(codec.writeAsString(forwarded)).doesNotContain("policyId", "reason", "kind");
        assertThat(codec.writeAsString(blocked)).doesNotContain("shopStatus");
        assertThat(codec.jsonMapper().readTree(codec.writeAsString(unknown)).size()).isEqualTo(2);
    }

    @Test
    void rejectsIntermediateAndContradictoryGatewayDecisions() {
        UUID id = UUID.randomUUID();
        for (String intermediate : List.of("ALLOW", "BLOCK")) {
            var json = codec.jsonMapper().createObjectNode().put("requestId", id.toString()).put("decision", intermediate);
            assertThatThrownBy(() -> codec.read(json.toString(), GatewayDecision.class))
                    .isInstanceOf(ContractValidationException.class);
        }
        for (var invalid : List.of(
                new GatewayDecision(id, GatewayDecision.DecisionEnum.FORWARDED),
                new GatewayDecision(id, GatewayDecision.DecisionEnum.FORWARDED).shopStatus(200).policyId("gateway.route"),
                new GatewayDecision(id, GatewayDecision.DecisionEnum.BLOCKED),
                new GatewayDecision(id, GatewayDecision.DecisionEnum.BLOCKED).shopStatus(401)
                        .kind(GatewayDecision.KindEnum.SECURITY).policyId("gateway.jwt").reason("INVALID_TOKEN"),
                new GatewayDecision(id, GatewayDecision.DecisionEnum.UNKNOWN).shopStatus(200),
                new GatewayDecision(id, GatewayDecision.DecisionEnum.UNKNOWN).reason("RUN_OPEN"))) {
            assertThatThrownBy(() -> codec.validate(invalid))
                    .as(invalid.toString()).isInstanceOf(ContractValidationException.class);
        }
    }

    @Test
    void rejectsUnstructuredOrSensitiveDecisionData() {
        var decision = new GatewayDecision(UUID.randomUUID(), GatewayDecision.DecisionEnum.BLOCKED)
                .policyId("gateway.jwt").kind(GatewayDecision.KindEnum.SECURITY).reason("TOKEN_EXPIRED");
        String valid = codec.writeAsString(decision);
        assertThatThrownBy(() -> codec.read(valid.replace("TOKEN_EXPIRED", "Bearer value"), GatewayDecision.class))
                .isInstanceOf(ContractValidationException.class);
        assertThatThrownBy(() -> codec.read(valid.replace("}", ",\"token\":\"value\"}"), GatewayDecision.class))
                .isInstanceOf(ContractValidationException.class);
    }

    @Test
    void enforcesRequiredNullablePropertiesOnAccessLogRunReportAndAnalysisStatus() {
        // Missing "user", "route", "user_agent", "req_hash" keys in AccessLog must fail even though they are nullable
        String accessLogMissingNullableKeys = """
                {
                  "sequence": 1,
                  "requestId": "00000000-0000-4000-8000-000000000010",
                  "time": "2026-10-23T12:00:00Z",
                  "remote_addr": "192.0.2.10",
                  "method": "GET",
                  "path": "/api/v1/orders/123",
                  "status": 404,
                  "bytes": 162,
                  "request_time": 0.012
                }
                """;
        assertThatThrownBy(() -> codec.read(accessLogMissingNullableKeys, AccessLog.class))
                .isInstanceOf(ContractValidationException.class)
                .hasMessageContaining("user");

        // Present with null values is valid
        String accessLogWithExplicitNulls = """
                {
                  "sequence": 1,
                  "requestId": "00000000-0000-4000-8000-000000000010",
                  "time": "2026-10-23T12:00:00Z",
                  "remote_addr": "192.0.2.10",
                  "user": null,
                  "method": "GET",
                  "path": "/api/v1/orders/123",
                  "route": null,
                  "status": 401,
                  "bytes": 120,
                  "request_time": 0.005,
                  "user_agent": null,
                  "req_hash": null
                }
                """;
        AccessLog log = codec.read(accessLogWithExplicitNulls, AccessLog.class);
        assertThat(log.getUser()).isNull();
        assertThat(log.getRoute()).isNull();

        // Missing "incidents" in RunReport must fail, whereas "incidents": null is valid
        String runReportMissingIncidents = """
                {
                  "runId": "00000000-0000-4000-8000-000000000020",
                  "mode": "VULNERABLE",
                  "state": "INCONCLUSIVE",
                  "gatewayDecisions": null,
                  "gatewayDecisionsComplete": false,
                  "cases": []
                }
                """;
        assertThatThrownBy(() -> codec.read(runReportMissingIncidents, RunReport.class))
                .isInstanceOf(ContractValidationException.class)
                .hasMessageContaining("incidents");

        String runReportNullIncidents = """
                {
                  "runId": "00000000-0000-4000-8000-000000000020",
                  "mode": "VULNERABLE",
                  "state": "INCONCLUSIVE",
                  "gatewayDecisions": null,
                  "gatewayDecisionsComplete": false,
                  "cases": [],
                  "incidents": null
                }
                """;
        RunReport runReport = codec.read(runReportNullIncidents, RunReport.class);
        assertThat(runReport.getIncidents()).isNull();

        // Missing "observedRequestIds" in AnalysisStatus must fail, whereas "observedRequestIds": null is valid
        String statusMissingObserved = """
                {
                  "instanceId": "00000000-0000-4000-8000-000000000099",
                  "state": "ACCEPTING"
                }
                """;
        assertThatThrownBy(() -> codec.read(statusMissingObserved, AnalysisStatus.class))
                .isInstanceOf(ContractValidationException.class)
                .hasMessageContaining("observedRequestIds");

        String statusNullObserved = """
                {
                  "instanceId": "00000000-0000-4000-8000-000000000099",
                  "state": "ACCEPTING",
                  "observedRequestIds": null
                }
                """;
        AnalysisStatus status = codec.read(statusNullObserved, AnalysisStatus.class);
        assertThat(status.getObservedRequestIds()).isNull();
    }

    @Test
    void validatesProblemCodeAndStatusConsistency() {
        var validProblem = new Problem(
                Problem.TypeEnum.URN_LAB_PROBLEM_HTTP_ERROR,
                "Conflict error",
                409,
                Problem.CodeEnum.CONFLICT,
                UUID.fromString("00000000-0000-4000-8000-000000000010")
        );
        String json = codec.writeAsString(validProblem);
        assertThat(codec.read(json, Problem.class)).isEqualTo(validProblem);

        var mismatchedStatusProblem = new Problem(
                Problem.TypeEnum.URN_LAB_PROBLEM_HTTP_ERROR,
                "Wrong status for conflict",
                400,
                Problem.CodeEnum.CONFLICT,
                UUID.fromString("00000000-0000-4000-8000-000000000010")
        );
        assertThatThrownBy(() -> codec.writeAsString(mismatchedStatusProblem))
                .isInstanceOf(ContractValidationException.class)
                .hasMessageContaining("status");
    }

    @Test
    void serializesAndDeserializesTrialState() {
        var trial = new Trial(
                UUID.fromString("00000000-0000-4000-8000-000000000030"),
                Set.of(Trial.FamiliesEnum.BOLA, Trial.FamiliesEnum.REPLAY),
                42,
                Trial.StateEnum.RUNNING,
                OffsetDateTime.parse("2026-10-23T12:00:00Z"),
                10L,
                3L,
                false
        );
        String json = codec.writeAsString(trial);
        Trial restored = codec.read(json, Trial.class);
        assertThat(restored).isEqualTo(trial);
    }

}
