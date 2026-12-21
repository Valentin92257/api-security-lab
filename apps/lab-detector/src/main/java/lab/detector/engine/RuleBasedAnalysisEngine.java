package lab.detector.engine;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

import lab.contracts.detector.model.Incident;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Reads the snapshot once and gives every family its own state for this analysis. */
@Component
public class RuleBasedAnalysisEngine implements AnalysisEngine {
    private final Clock clock;
    private final List<Supplier<RuleFamily>> familyFactories;

    @Autowired
    public RuleBasedAnalysisEngine(Clock clock) {
        this(clock, List.of(CredentialStuffingDetector::new, BolaDetector::new));
    }

    RuleBasedAnalysisEngine(Clock clock, List<Supplier<RuleFamily>> familyFactories) {
        this.clock = clock;
        this.familyFactories = List.copyOf(familyFactories);
    }

    @Override
    public List<Incident> analyze(UUID runId, Stream<Observation> observations) {
        var families = familyFactories.stream().map(Supplier::get).toList();
        observations.forEachOrdered(observation -> {
            for (RuleFamily family : families) {
                family.accept(observation);
            }
        });

        var detectedAt = OffsetDateTime.now(clock);
        var incidents = new ArrayList<Incident>();
        for (RuleFamily family : families) {
            incidents.addAll(family.incidents(runId, detectedAt));
        }
        return List.copyOf(incidents);
    }
}
