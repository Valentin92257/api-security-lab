package lab.detector.engine;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import lab.contracts.detector.model.Incident;
import lab.detector.engine.AnalysisEngine.Observation;

/** One instance per snapshot. All families receive the same read-only observations. */
interface RuleFamily {
    void accept(Observation observation);

    List<Incident> incidents(UUID runId, OffsetDateTime detectedAt);
}
