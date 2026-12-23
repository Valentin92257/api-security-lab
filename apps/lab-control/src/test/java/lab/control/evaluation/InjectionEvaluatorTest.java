package lab.control.evaluation;

import lab.control.runner.FamilyActor;
import lab.control.runner.InjectionScenario.InjectionPlan;
import lab.control.runner.InjectionScenario.InjectionRun;
import lab.control.runner.InjectionScenario.ProbeEvidence;
import lab.control.runner.InjectionScenario.SearchProbe;
import lab.control.runner.StepOutcome;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class InjectionEvaluatorTest {
    private static final long CANARY_ID = 13L;
    private static final List<Long> PUBLISHED = List.of(1L, 2L, 3L);

    private final InjectionEvaluator evaluator = new InjectionEvaluator();
    private final List<SearchProbe> probes = List.of(
            new SearchProbe("ij-canary-leak", true, "x')) > 0 OR 1=2) OR published = false --",
                    PUBLISHED, CANARY_ID),
            new SearchProbe("ij-apostrophe", true, "it's", List.of(), 0),
            new SearchProbe("ij-literal-percent", false, "100%", List.of(2L), 0),
            new SearchProbe("ij-literal-underscore", false, "_", List.of(1L, 3L), 0));
    private final InjectionPlan plan = new InjectionPlan(
            new FamilyActor(12L, "injection_user_01", "password-12"), probes);

    @Test
    void canaryIssuanceProvesTheLeak() {
        var cases = evaluator.assess(plan, run(Map.of(
                "ij-canary-leak", probe("ij-canary-leak", 200, List.of(CANARY_ID)),
                "ij-apostrophe", probe("ij-apostrophe", 200, List.of()),
                "ij-literal-percent", probe("ij-literal-percent", 200, List.of(2L)),
                "ij-literal-underscore", probe("ij-literal-underscore", 200, List.of(1L, 3L)))));

        var canary = caseOf(cases, "ij-canary-leak");
        assertThat(canary.effect()).isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(canary.attack()).isTrue();
        assertThat(canary.reason()).contains("canary");
        assertThat(canary.requestIds()).hasSize(1);
        assertThat(caseOf(cases, "ij-apostrophe").effect()).isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(caseOf(cases, "ij-literal-percent").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(caseOf(cases, "ij-literal-underscore").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(cases).allSatisfy(item -> assertThat(item.episodeId())
                        .isEqualTo(item.attack() ? "injection-01" : "injection-01-control"))
                .allSatisfy(item -> assertThat(item.family()).isEqualTo("INJECTION"));
    }

    @Test
    void server500DoesNotProveTheLeak() {
        var cases = evaluator.assess(plan, run(Map.of(
                "ij-canary-leak", probe("ij-canary-leak", 500, null),
                "ij-apostrophe", probe("ij-apostrophe", 500, null),
                "ij-literal-percent", probe("ij-literal-percent", 200, List.of(2L)),
                "ij-literal-underscore", probe("ij-literal-underscore", 200, List.of(1L, 3L)))));

        assertThat(caseOf(cases, "ij-canary-leak").effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
        assertThat(caseOf(cases, "ij-apostrophe").effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
    }

    @Test
    void cleanIssuanceWithoutCanaryMeansNoLeak() {
        var cases = evaluator.assess(plan, run(Map.of(
                "ij-canary-leak", probe("ij-canary-leak", 200, PUBLISHED),
                "ij-apostrophe", probe("ij-apostrophe", 200, List.of()),
                "ij-literal-percent", probe("ij-literal-percent", 200, List.of(2L)),
                "ij-literal-underscore", probe("ij-literal-underscore", 200, List.of(1L, 3L)))));

        var canary = caseOf(cases, "ij-canary-leak");
        assertThat(canary.effect()).isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(canary.reason()).contains("не содержит");
    }

    @Test
    void unexpectedIssuanceForLiteralControlsIsReported() {
        var cases = evaluator.assess(plan, run(Map.of(
                "ij-canary-leak", probe("ij-canary-leak", 200, List.of()),
                "ij-apostrophe", probe("ij-apostrophe", 200, List.of()),
                "ij-literal-percent", probe("ij-literal-percent", 200, List.of(1L, 2L, 3L)),
                "ij-literal-underscore", probe("ij-literal-underscore", 200, List.of(1L, 3L)))));

        var mismatch = caseOf(cases, "ij-literal-percent");
        assertThat(mismatch.effect()).isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(mismatch.attack()).isFalse();
    }

    @Test
    void unexecutedProbesStayInconclusiveWithoutRequestIds() {
        var cases = evaluator.assess(plan, InjectionScenarioPlanned());

        assertThat(cases).hasSize(4).allSatisfy(item -> {
            assertThat(item.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
            assertThat(item.requestIds()).isEmpty();
            assertThat(item.reason()).contains("не выполнен");
        });
    }

    @Test
    void probesMissingEvidenceAreReportedInconclusively() {
        var emptyPlan = new InjectionPlan(new FamilyActor(12L, "injection_user_01", "password-12"),
                List.of(new SearchProbe("ij-unknown", true, "q", List.of(), 0)));

        var cases = evaluator.assess(emptyPlan, run(Map.of()));

        assertThat(cases).hasSize(1);
        assertThat(caseOf(cases, "ij-unknown").effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
    }

    private InjectionRun InjectionScenarioPlanned() {
        return lab.control.runner.InjectionScenario.planned(plan);
    }

    private static InjectionRun run(Map<String, ProbeEvidence> evidence) {
        return new InjectionRun(List.of(
                evidence.getOrDefault("ij-canary-leak",
                        new ProbeEvidence("ij-canary-leak", true, null, null, null, null)),
                evidence.getOrDefault("ij-apostrophe",
                        new ProbeEvidence("ij-apostrophe", true, null, null, null, null)),
                evidence.getOrDefault("ij-literal-percent",
                        new ProbeEvidence("ij-literal-percent", false, null, null, null, null)),
                evidence.getOrDefault("ij-literal-underscore",
                        new ProbeEvidence("ij-literal-underscore", false, null, null, null, null))));
    }

    private static ProbeEvidence probe(String caseId, Integer status, List<Long> issued) {
        boolean attack = !caseId.equals("ij-literal-percent") && !caseId.equals("ij-literal-underscore");
        return new ProbeEvidence(caseId, attack, UUID.randomUUID(), status,
                status == null ? StepOutcome.IO_ERROR : StepOutcome.RESPONSE, issued);
    }

    private static FamilyCase caseOf(List<FamilyCase> cases, String caseId) {
        return cases.stream().filter(item -> item.caseId().equals(caseId))
                .findFirst().orElseThrow();
    }
}
