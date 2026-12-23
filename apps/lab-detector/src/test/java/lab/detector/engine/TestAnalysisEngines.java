package lab.detector.engine;

import java.time.Clock;
import java.util.List;

public final class TestAnalysisEngines {
    private TestAnalysisEngines() {
    }

    public static RuleBasedAnalysisEngine create(Clock clock) {
        var rules = new RuleFamilyConfiguration();
        return new RuleBasedAnalysisEngine(clock, List.of(rules.credentialStuffingFactory(), bolaFactory()));
    }

    static RuleFamilyFactory bolaFactory() {
        var properties = new BolaProperties(List.of(
                new BolaProperties.Resource("/api/v1/users/{id}", true, false),
                new BolaProperties.Resource("/api/v1/orders/{id}", false, true)));
        return new RuleFamilyConfiguration().bolaFactory(properties);
    }
}
