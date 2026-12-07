package lab.control.trial;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lab.contracts.control.model.TrialReport;
import lab.contracts.json.ContractJsonCodec;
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

    public TrialSnapshot insert(UUID id, List<String> families, int seed, UUID key, Integer requestedSeed) {
        TrialSnapshot trial = jdbc.sql("""
                INSERT INTO control.trials (trial_id, families, seed, idempotency_key, requested_seed, state)
                VALUES (:id, CAST(:families AS jsonb), :seed, :key, :requestedSeed, 'PREPARING') RETURNING *
                """).param("id", id).param("families", json.writeValueAsString(families))
                .param("seed", seed).param("key", key).param("requestedSeed", requestedSeed, Types.INTEGER)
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
                rs.getBoolean("cleanup_safe"), rs.getString("error"));
    }
}
