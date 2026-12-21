package lab.detector.engine;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import lab.contracts.detector.model.Incident;
import org.springframework.stereotype.Component;

/** Reads the snapshot once and gives every family its own state for this analysis. */
@Component
public class RuleBasedAnalysisEngine implements AnalysisEngine {
    private final Clock clock;
    private final List<RuleFamilyFactory> familyFactories;

    RuleBasedAnalysisEngine(Clock clock, List<RuleFamilyFactory> familyFactories) {
        this.clock = clock;
        this.familyFactories = List.copyOf(familyFactories);
    }

    @Override
    public List<Incident> analyze(UUID runId, Stream<Observation> observations) {
        var families = familyFactories.stream().map(RuleFamilyFactory::create).toList();
        observations.forEachOrdered(observation -> {
            for (RuleFamily family : families) {
                family.accept(observation);
            }
        });

        var detectedAt = OffsetDateTime.now(clock);
        return families.stream()
                .flatMap(family -> family.incidents(runId, detectedAt).stream())
                .toList();
    }
}
