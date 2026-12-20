package lab.control.evaluation;

import lab.control.fixture.model.BusinessSnapshot;
import lab.control.fixture.model.BusinessSnapshot.SnapshotCartItem;
import lab.control.fixture.model.BusinessSnapshot.SnapshotCouponCounter;
import lab.control.fixture.model.BusinessSnapshot.SnapshotOrder;
import lab.control.fixture.model.BusinessSnapshot.SnapshotOrderItem;
import lab.control.runner.CheckoutObservation;
import lab.control.runner.ReplayScenario.ReplayCaseEvidence;
import lab.control.runner.ReplayScenario.ReplayPlan;
import lab.control.runner.ReplayScenario.ReplayRun;
import lab.control.runner.FamilyActor;
import lab.control.runner.StepOutcome;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReplayEvaluatorTest {
    private static final long ATTACK_USER = 10L;
    private static final long BENIGN_USER = 11L;
    private static final long CART = 10L;

    private final ReplayEvaluator evaluator = new ReplayEvaluator();
    private final ReplayPlan plan = new ReplayPlan(
            new FamilyActor(ATTACK_USER, "replay_user_01", "password-01"),
            new FamilyActor(BENIGN_USER, "replay_user_02", "password-02"));

    @Test
    void duplicateOrderForTheSameKeyProvesReplayEffect() {
        long original = 101L;
        long duplicate = 102L;
        var snapshot = snapshot(List.of(
                order(original, ATTACK_USER, 1, 50_000),
                order(duplicate, ATTACK_USER, 1, 50_000),
                order(110L, BENIGN_USER, 1, 40_000)));

        var result = evaluator.assess(plan, run(List.of(
                evidence("rp-same-request", true, ATTACK_USER,
                        checkout(original, 201, false), checkout(duplicate, 201, false)),
                evidence("rp-changed-body", true, ATTACK_USER, null, null),
                evidence("rp-new-key-same-revision", true, ATTACK_USER, null, null),
                evidence("rp-benign-retry", false, BENIGN_USER, null, null),
                evidence("rp-new-revision", false, BENIGN_USER, null, null))), snapshot);

        var sameRequest = caseOf(result, "rp-same-request");
        assertThat(sameRequest.effect()).isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(sameRequest.attack()).isTrue();
        assertThat(result).filteredOn(item -> item.caseId().startsWith("rp-")
                        && !item.caseId().equals("rp-same-request"))
                .allSatisfy(item -> assertThat(item.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE))
                .hasSize(4);
    }

    @Test
    void replayedAnswerWithSingleOrderMeansNoEffect() {
        long original = 101L;
        var snapshot = snapshot(List.of(
                order(101L, ATTACK_USER, 1, 50_000),
                order(103L, ATTACK_USER, 2, 50_000),
                order(104L, ATTACK_USER, 3, 50_000),
                order(110L, BENIGN_USER, 1, 40_000),
                order(111L, BENIGN_USER, 2, 42_000)));
        var run = run(List.of(
                evidence("rp-same-request", true, ATTACK_USER,
                        checkout(101L, 201, false), checkout(101L, 201, true)),
                evidence("rp-changed-body", true, ATTACK_USER,
                        checkout(103L, 201, false), checkout(103L, 409, null)),
                evidence("rp-new-key-same-revision", true, ATTACK_USER,
                        checkout(104L, 201, false), checkout(104L, 409, null)),
                evidence("rp-benign-retry", false, BENIGN_USER,
                        checkout(110L, 201, false), checkout(110L, 201, true)),
                evidence("rp-new-revision", false, BENIGN_USER, checkout(111L, 201, false), null)));

        var result = evaluator.assess(plan, run, snapshot);

        assertThat(result).hasSize(5).allSatisfy(item -> {
            assertThat(item.effect()).isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
            assertThat(item.episodeId())
                    .isEqualTo(item.attack() ? "replay-01" : "replay-01-control");
        });
        assertThat(caseOf(result, "rp-changed-body").reason()).contains("отклонён");
    }


    @Test
    void benignDuplicateOrderIsReportedAsObservedMisbehavior() {
        long original = 110L;
        long duplicate = 111L;
        var snapshot = snapshot(List.of(
                order(110L, BENIGN_USER, 1, 40_000),
                order(111L, BENIGN_USER, 1, 40_000)));

        var result = evaluator.assess(plan, run(List.of(
                evidence("rp-same-request", true, ATTACK_USER, null, null),
                evidence("rp-changed-body", true, ATTACK_USER, null, null),
                evidence("rp-new-key-same-revision", true, ATTACK_USER, null, null),
                evidence("rp-benign-retry", false, BENIGN_USER,
                        checkout(original, 201, false), checkout(duplicate, 201, false)),
                evidence("rp-new-revision", false, BENIGN_USER, checkout(112L, 201, false), null))),
                snapshot);

        var benignRetry = caseOf(result, "rp-benign-retry");
        assertThat(benignRetry.attack()).isFalse();
        assertThat(benignRetry.effect()).isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
    }

    @Test
    void unexecutedChecksStayInconclusive() {
        var result = evaluator.assess(plan,
                lab.control.runner.ReplayScenario.planned(plan), snapshot(List.of()));

        assertThat(result).hasSize(5).allSatisfy(item -> {
            assertThat(item.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
            assertThat(item.requestIds()).isEmpty();
        });
    }

    private static ReplayRun run(List<ReplayCaseEvidence> cases) {
        return new ReplayRun(cases);
    }

    private static ReplayCaseEvidence evidence(String caseId, boolean attack, long userId,
                                                CheckoutObservation original, CheckoutObservation attempt) {
        return new ReplayCaseEvidence(caseId, attack, userId, original, attempt);
    }

    private static CheckoutObservation checkout(long orderId, Integer status, Boolean replayed) {
        if (status == null) {
            return null;
        }
        return new CheckoutObservation(UUID.randomUUID(), status,
                StepOutcome.RESPONSE, status / 100 == 4 && status != 404 ? null : orderId, replayed);
    }

    private static FamilyCase caseOf(List<FamilyCase> cases, String caseId) {
        return cases.stream().filter(item -> item.caseId().equals(caseId))
                .findFirst().orElseThrow();
    }

    private static SnapshotOrder order(long id, long userId, long cartRevision, long total) {
        return new SnapshotOrder(id, userId, 100 + id, cartRevision, null, total, 0, total,
                Instant.parse("2026-12-14T12:00:00Z"),
                List.of(new SnapshotOrderItem(id, 1L, 1, total)));
    }

    private static BusinessSnapshot snapshot(List<SnapshotOrder> orders) {
        return new BusinessSnapshot(orders, List.of(
                new SnapshotCartItem(CART, 1L, 1)), List.of(
                new SnapshotCouponCounter(1L, 1)), List.of());
    }
}
