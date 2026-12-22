package lab.control.trial;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import lab.contracts.control.model.CaseResult;
import lab.contracts.control.model.CaseResult.DetectionEnum;
import lab.contracts.control.model.CaseResult.LabelEnum;
import lab.contracts.control.model.IncidentAssessment.VerdictEnum;
import lab.contracts.control.model.RunReport;
import lab.contracts.control.model.TrialReport;
import lab.contracts.json.ContractJsonCodec;
import lab.contracts.runtime.model.GatewayDecision;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class TrialRepository {
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ContractJsonCodec codec;

    public TrialRepository(JdbcClient jdbc, JsonMapper json, ContractJsonCodec codec) {
        this.jdbc = jdbc;
        this.json = json;
        this.codec = codec;
    }

    public Optional<UUID> lockSlot() {
        return jdbc.sql("SELECT trial_id FROM control.execution_slot WHERE id = 1 FOR UPDATE")
                .query((rs, row) -> Optional.ofNullable(rs.getObject(1, UUID.class))).single();
    }

    public Optional<TrialSnapshot> findRequest(UUID key) {
        return jdbc.sql("SELECT * FROM control.trials WHERE idempotency_key = :key").param("key", key)
                .query(this::map).optional();
    }

    public TrialSnapshot insert(UUID id, List<String> families, int seed, UUID key, Integer requestedSeed,
                                String requestedName, OffsetDateTime requestedBusinessTimeBase) {
        TrialSnapshot trial = jdbc.sql("""
                INSERT INTO control.trials (trial_id, families, seed, idempotency_key, requested_seed,
                    requested_name, requested_business_time_base, state)
                VALUES (:id, CAST(:families AS jsonb), :seed, :key, :requestedSeed, :requestedName,
                    CAST(:requestedBusinessTimeBase AS timestamptz), 'PREPARING') RETURNING *
                """).param("id", id).param("families", json.writeValueAsString(families))
                .param("seed", seed).param("key", key).param("requestedSeed", requestedSeed, Types.INTEGER)
                .param("requestedName", requestedName, Types.VARCHAR)
                .param("requestedBusinessTimeBase", requestedBusinessTimeBase == null
                        ? null : requestedBusinessTimeBase.toString(), Types.VARCHAR)
                .query(this::map).single();
        jdbc.sql("UPDATE control.execution_slot SET trial_id = :id WHERE id = 1")
                .param("id", id).update();
        return trial;
    }

    public Optional<TrialSnapshot> find(UUID id) {
        return jdbc.sql("SELECT * FROM control.trials WHERE trial_id = :id")
                .param("id", id).query(this::map).optional();
    }

    public List<TrialSnapshot> list(int limit, int offset) {
        return jdbc.sql("""
                SELECT * FROM control.trials ORDER BY created_at DESC, trial_id DESC
                LIMIT :limit OFFSET :offset
                """).param("limit", limit).param("offset", offset).query(this::map).list();
    }

    public long count() {
        return jdbc.sql("SELECT count(*) FROM control.trials").query(Long.class).single();
    }

    public void progress(UUID id, TrialState state, long planned, long finished) {
        jdbc.sql("""
                UPDATE control.trials
                SET state = :state, planned_steps = :planned, finished_steps = :finished
                WHERE trial_id = :id
                """).param("id", id).param("state", state.name()).param("planned", planned)
                .param("finished", finished).update();
    }

    public boolean requestCancellation(UUID id) {
        return jdbc.sql("""
                UPDATE control.trials SET cancel_requested = true
                WHERE trial_id = :id AND state IN ('PREPARING', 'RUNNING', 'FINALIZING')
                """).param("id", id).update() == 1;
    }

    public boolean cancellationRequested(UUID id) {
        return jdbc.sql("SELECT cancel_requested FROM control.trials WHERE trial_id = :id")
                .param("id", id).query(Boolean.class).single();
    }

    public Optional<TrialReport> findReport(UUID id) {
        return jdbc.sql("SELECT report FROM control.trial_reports WHERE trial_id = :id").param("id", id)
                .query((row, _) -> codec.read(row.getString(1), TrialReport.class)).optional();
    }

    @Transactional
    public void finish(TrialReport report, boolean cleanupSafe, String error) {
        UUID id = report.getTrialId();
        boolean cancelled = jdbc.sql("""
                SELECT cancel_requested FROM control.trials WHERE trial_id = :id FOR UPDATE
                """).param("id", id).query(Boolean.class).single();
        if (cancelled && report.getState() == TrialReport.StateEnum.COMPLETED) {
            report.setState(TrialReport.StateEnum.CANCELLED);
        }
        for (RunReport run : report.getRuns()) {
            verifyRequestLinks(id, run);
        }
        jdbc.sql("INSERT INTO control.trial_reports (trial_id, report) VALUES (:id, CAST(:report AS jsonb))")
                .param("id", id).param("report", codec.writeAsString(report)).update();
        jdbc.sql("""
                UPDATE control.trials SET state = :state, cleanup_safe = :cleanupSafe, error = :error
                WHERE trial_id = :id
                """).param("id", id).param("state", report.getState().name())
                .param("cleanupSafe", cleanupSafe).param("error", error, Types.VARCHAR).update();
        if (cleanupSafe) {
            jdbc.sql("UPDATE control.execution_slot SET trial_id = NULL WHERE id = 1 AND trial_id = :id")
                    .param("id", id).update();
        }
    }

    private void verifyRequestLinks(UUID trialId, RunReport run) {
        boolean complete = Boolean.TRUE.equals(run.getGatewayDecisionsComplete());
        var decisions = run.getGatewayDecisions();
        if (run.getState() == RunReport.StateEnum.COMPLETED && (!complete || run.getIncidents() == null)) {
            throw new IllegalArgumentException("Completed run requires final Gateway and Detector results");
        }
        if ((complete && decisions == null) || (!complete && decisions != null && decisions.isEmpty())) {
            throw new IllegalArgumentException("Gateway decisions do not match the completeness flag");
        }
        var saved = new HashSet<>(jdbc.sql("""
                SELECT request_id FROM control.step_results
                WHERE trial_id = :trialId AND run_id = :runId AND target = :target
                """).param("trialId", trialId).param("runId", run.getRunId()).param("target", run.getMode().name())
                .query(UUID.class).list());
        var byRequest = new HashMap<UUID, GatewayDecision>();
        if (decisions != null) {
            for (var decision : decisions) {
                UUID id = decision.getRequestId();
                if (!saved.contains(id)) {
                    throw new IllegalArgumentException("Gateway decision does not belong to this run");
                }
                if (byRequest.putIfAbsent(id, decision) != null) {
                    throw new IllegalArgumentException("Duplicate gateway decision for one request");
                }
            }
        }
        if (complete && !byRequest.keySet().equals(saved)) {
            throw new IllegalArgumentException("Missing gateway decisions for saved requests");
        }
        var cases = new HashSet<String>();
        var episodes = new HashMap<String, CaseResult>();
        for (var check : run.getCases()) {
            if (!cases.add(check.getCaseId())) {
                throw new IllegalArgumentException("Duplicate case in run");
            }
            if (!saved.containsAll(check.getRequestIds())) {
                throw new IllegalArgumentException("Case references a request outside this run");
            }
            var expected = GatewayDecisionMapper.summarize(check.getRequestIds(), byRequest, complete);
            if (check.getGatewayDecision() != expected) {
                throw new IllegalArgumentException("Case gateway decision disagrees with its requests");
            }
            var first = episodes.putIfAbsent(check.getEpisodeId(), check);
            if (first != null && (first.getFamily() != check.getFamily() || first.getLabel() != check.getLabel()
                    || first.getDetection() != check.getDetection())) {
                throw new IllegalArgumentException("Cases in one episode disagree on family, label or detection");
            }
        }
        verifyIncidentLinks(run, episodes);
    }

    private static void verifyIncidentLinks(RunReport run, Map<String, CaseResult> episodes) {
        if (run.getIncidents() == null) {
            if (episodes.values().stream().anyMatch(check -> check.getDetection() != DetectionEnum.INCONCLUSIVE)) {
                throw new IllegalArgumentException("Unavailable incidents require inconclusive detection");
            }
            return;
        }
        var ids = new HashSet<UUID>();
        for (var assessment : run.getIncidents()) {
            if (!ids.add(assessment.getIncident().getIncidentId())) {
                throw new IllegalArgumentException("Duplicate incident in run");
            }
            boolean matchedAttack = false;
            for (String id : assessment.getMatchedEpisodeIds()) {
                var episode = episodes.get(id);
                if (episode == null) {
                    throw new IllegalArgumentException("Incident references an unknown episode");
                }
                matchedAttack |= episode.getLabel() == LabelEnum.ATTACK;
            }
            var verdict = assessment.getVerdict();
            if ((verdict == VerdictEnum.TRUE_POSITIVE && !matchedAttack)
                    || (verdict == VerdictEnum.FALSE_POSITIVE && matchedAttack)) {
                throw new IllegalArgumentException("Incident verdict disagrees with its episode labels");
            }
        }
    }

    public void markInterrupted(UUID id) {
        jdbc.sql("""
                UPDATE control.trials SET state = 'INCONCLUSIVE', cleanup_safe = false,
                    error = 'Control restarted before the trial finished; execution was not resumed'
                WHERE trial_id = :id AND state IN ('PREPARING', 'RUNNING', 'FINALIZING')
                """).param("id", id).update();
    }

    private TrialSnapshot map(ResultSet rs, int row) throws SQLException {
        return new TrialSnapshot(rs.getObject("trial_id", UUID.class),
                Arrays.asList(json.readValue(rs.getString("families"), String[].class)),
                rs.getInt("seed"), rs.getObject("requested_seed", Integer.class), rs.getString("state"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getLong("planned_steps"), rs.getLong("finished_steps"),
                rs.getBoolean("cleanup_safe"), rs.getString("error"), rs.getString("requested_name"),
                rs.getObject("requested_business_time_base", OffsetDateTime.class));
    }
}
