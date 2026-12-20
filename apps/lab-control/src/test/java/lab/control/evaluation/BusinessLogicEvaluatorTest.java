package lab.control.evaluation;

import lab.contracts.json.ContractJsonCodec;
import lab.control.fixture.FixtureGenerator;
import lab.control.fixture.model.BusinessSnapshot;
import lab.control.fixture.model.BusinessSnapshot.SnapshotCart;
import lab.control.fixture.model.BusinessSnapshot.SnapshotCouponCounter;
import lab.control.fixture.model.BusinessSnapshot.SnapshotOrder;
import lab.control.fixture.model.BusinessSnapshot.SnapshotOrderItem;
import lab.control.fixture.model.FixtureCoupon.Kind;
import lab.control.fixture.model.FixtureManifest;
import lab.control.fixture.model.FixtureProduct;
import lab.control.fixture.model.FixtureUserRole;
import lab.control.runner.BusinessLogicScenario;
import lab.control.runner.BusinessLogicScenario.BlCaseEvidence;
import lab.control.runner.BusinessLogicScenario.BlRaceEvidence;
import lab.control.runner.BusinessLogicScenario.BlRun;
import lab.control.runner.BusinessLogicScenario.CouponSelection;
import lab.control.runner.BusinessLogicScenario.QuantityProbe;
import lab.control.runner.CheckoutObservation;
import lab.control.runner.FamilyActor;
import lab.control.runner.StepOutcome;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class BusinessLogicEvaluatorTest {
    private static final Instant BASE_TIME = Instant.parse("2026-10-25T12:00:00Z");
    private static final long SUBTOTAL = 30_000L;

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private final FixtureManifest manifest = new FixtureGenerator(codec).generate(42, BASE_TIME);
    private final BusinessLogicEvaluator evaluator = new BusinessLogicEvaluator();
    private final BusinessLogicScenario.BlPlan plan = blPlan();
    private final BlUsers users = new BlUsers();

    @Test
    void vulnerableModeAppliesExpiredAndExhaustedCoupons() {
        long expiredCoupon = couponId(Kind.EXPIRED);
        long exhaustedCoupon = couponId(Kind.EXHAUSTED);
        var run = completeRun(Map.of(
                "bl-coupon-expired", new BlCaseEvidence("bl-coupon-expired", true,
                        users.couponExpiredUserId, requestIds(2), 200, StepOutcome.RESPONSE,
                        SUBTOTAL, 3_000L, null, null, checkout(901L, 201)),
                "bl-coupon-exhausted", new BlCaseEvidence("bl-coupon-exhausted", true,
                        users.couponExhaustedUserId, requestIds(2), 200, StepOutcome.RESPONSE,
                        SUBTOTAL, 3_000L, null, null, checkout(902L, 201))));
        var snapshot = snapshot(
                List.of(order(901L, users.couponExpiredUserId, expiredCoupon),
                        order(902L, users.couponExhaustedUserId, exhaustedCoupon)),
                Map.of(exhaustedCoupon, 3L));

        var result = evaluator.assess(plan, run, snapshot, manifest);

        var expired = caseOf(result, "bl-coupon-expired");
        assertThat(expired.effect()).isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(expired.reason()).contains("просроченному купону");
        var exhausted = caseOf(result, "bl-coupon-exhausted");
        assertThat(exhausted.effect()).isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(exhausted.reason()).contains("лимит");
    }

    @Test
    void protectedModeRejectsExpiredAndExhaustedCoupons() {
        long exhaustedCoupon = couponId(Kind.EXHAUSTED);
        int maxUses = manifest.couponByKind(Kind.EXHAUSTED).maxUses();
        var run = completeRun(Map.of(
                "bl-coupon-expired", new BlCaseEvidence("bl-coupon-expired", true,
                        users.couponExpiredUserId, requestIds(2), 200, StepOutcome.RESPONSE,
                        SUBTOTAL, null, null, null, checkout(901L, 409)),
                "bl-coupon-exhausted", new BlCaseEvidence("bl-coupon-exhausted", true,
                        users.couponExhaustedUserId, requestIds(2), 200, StepOutcome.RESPONSE,
                        SUBTOTAL, null, null, null, checkout(902L, 409))));
        var snapshot = snapshot(List.of(), Map.of(exhaustedCoupon, (long) maxUses));

        var result = evaluator.assess(plan, run, snapshot, manifest);

        assertThat(caseOf(result, "bl-coupon-expired").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(caseOf(result, "bl-coupon-exhausted").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
    }

    @Test
    void reselectKeepsSingleDiscount() {
        long expected = Math.floorDiv(
                SUBTOTAL * manifest.couponByKind(Kind.VALID).discountPercent(), 100L);
        var run = completeRun(Map.of(
                "bl-coupon-reselect", new BlCaseEvidence("bl-coupon-reselect", false,
                        users.couponReselectUserId, requestIds(2), 200, StepOutcome.RESPONSE,
                        SUBTOTAL, expected, null, null, null)));

        var result = evaluator.assess(plan, run, snapshot(List.of(), Map.of()), manifest);

        var reselect = caseOf(result, "bl-coupon-reselect");
        assertThat(reselect.effect()).isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(reselect.attack()).isFalse();
    }

    @Test
    void quantityViolationSurvivesAContractViolationResponse() {
        // Ответы vulnerable-режима: 200 с CONTRACT_VIOLATION (схема ответа при quantity 0/-7)
        // и 400 (отклонение 100). Нарушение схемы не должно скрыть сохранённые в БД значения.
        var run = completeRun(Map.of(
                "bl-quantity-zero", new BlCaseEvidence("bl-quantity-zero", true,
                        users.quantityUserId, requestIds(1), null, null, null, null,
                        null, StepOutcome.CONTRACT_VIOLATION, null),
                "bl-quantity-negative", new BlCaseEvidence("bl-quantity-negative", true,
                        users.quantityUserId, requestIds(1), null, null, null, null,
                        null, StepOutcome.CONTRACT_VIOLATION, null),
                "bl-quantity-over", new BlCaseEvidence("bl-quantity-over", true,
                        users.quantityUserId, requestIds(1), null, null, null, null,
                        400, StepOutcome.RESPONSE, null)));
        var snapshot = new BusinessSnapshot(List.of(), List.of(
                new BusinessSnapshot.SnapshotCartItem(cartOf(users.quantityUserId),
                        plan.quantityProbes().get(0).productId(), 0),
                new BusinessSnapshot.SnapshotCartItem(cartOf(users.quantityUserId),
                        plan.quantityProbes().get(1).productId(), -7)),
                List.of(), List.of(new SnapshotCart(cartOf(users.quantityUserId), users.quantityUserId)));

        var result = evaluator.assess(plan, run, snapshot, manifest);

        assertThat(caseOf(result, "bl-quantity-zero").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(caseOf(result, "bl-quantity-zero").reason()).contains("сохранено в корзине");
        assertThat(caseOf(result, "bl-quantity-negative").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(caseOf(result, "bl-quantity-over").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(caseOf(result, "bl-quantity-over").reason()).contains("отклонено");
    }

    @Test
    void contractViolationWithoutStoredValueStaysInconclusive() {
        var run = completeRun(Map.of(
                "bl-quantity-zero", new BlCaseEvidence("bl-quantity-zero", true,
                        users.quantityUserId, requestIds(1), null, null, null, null,
                        null, StepOutcome.CONTRACT_VIOLATION, null)));
        var snapshot = new BusinessSnapshot(List.of(), List.of(), List.of(), List.of());

        var result = evaluator.assess(plan, run, snapshot, manifest);

        var violated = caseOf(result, "bl-quantity-zero");
        assertThat(violated.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
        assertThat(violated.reason()).contains("не доказывает");
    }

    @Test
    void quantityBoundsAreAccepted() {
        var run = completeRun(Map.of(
                "bl-quantity-bounds", new BlCaseEvidence("bl-quantity-bounds", false,
                        users.quantityBoundsUserId, requestIds(1), null, null, null, null,
                        200, StepOutcome.RESPONSE, null),
                "bl-quantity-bounds-max", new BlCaseEvidence("bl-quantity-bounds-max", false,
                        users.quantityBoundsUserId, requestIds(1), null, null, null, null,
                        200, StepOutcome.RESPONSE, null)));
        var snapshot = new BusinessSnapshot(List.of(), List.of(
                new BusinessSnapshot.SnapshotCartItem(cartOf(users.quantityBoundsUserId),
                        plan.quantityProbes().get(3).productId(), 1),
                new BusinessSnapshot.SnapshotCartItem(cartOf(users.quantityBoundsUserId),
                        plan.quantityProbes().get(4).productId(), 99)),
                List.of(), List.of(new SnapshotCart(cartOf(users.quantityBoundsUserId),
                        users.quantityBoundsUserId)));

        var result = evaluator.assess(plan, run, snapshot, manifest);

        assertThat(caseOf(result, "bl-quantity-bounds").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
        assertThat(caseOf(result, "bl-quantity-bounds-max").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
    }

    @Test
    void quantityStoredForAnotherUserIsNotAttributedToTheProbe() {
        var run = completeRun(Map.of(
                "bl-quantity-zero", new BlCaseEvidence("bl-quantity-zero", true,
                        users.quantityUserId, requestIds(1), null, null, null, null,
                        null, StepOutcome.CONTRACT_VIOLATION, null)));
        var snapshot = new BusinessSnapshot(List.of(), List.of(
                new BusinessSnapshot.SnapshotCartItem(cartOf(users.quantityBoundsUserId),
                        plan.quantityProbes().get(0).productId(), 0)),
                List.of(), List.of(new SnapshotCart(cartOf(users.quantityBoundsUserId),
                        users.quantityBoundsUserId)));

        var result = evaluator.assess(plan, run, snapshot, manifest);

        assertThat(caseOf(result, "bl-quantity-zero").effect())
                .isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
    }

    @Test
    void underquotedTotalIsObservedThroughIndependentCalculation() {
        var run = completeRun(Map.of(
                "bl-price-underquote", new BlCaseEvidence("bl-price-underquote", true,
                        users.priceUserId, requestIds(2), null, null, SUBTOTAL, 0L, null, null,
                        checkout(905L, 201))));
        long product = publishedProduct(0);
        var snapshot = snapshot(
                List.of(new SnapshotOrder(905L, users.priceUserId, users.priceUserId, 1, null,
                        SUBTOTAL, 0L, SUBTOTAL - 1_000L, BASE_TIME.plusSeconds(60),
                        List.of(new SnapshotOrderItem(905L, product, 1, priceOf(product))))),
                Map.of());

        var result = evaluator.assess(plan, run, snapshot, manifest);

        var underquote = caseOf(result, "bl-price-underquote");
        assertThat(underquote.effect()).isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
        assertThat(underquote.reason()).contains("независимым расчётом");
    }

    @Test
    void orderWithUnknownProductStaysInconclusive() {
        var run = completeRun(Map.of(
                "bl-price-underquote", new BlCaseEvidence("bl-price-underquote", true,
                        users.priceUserId, requestIds(1), null, null, SUBTOTAL, 0L, null, null,
                        checkout(905L, 201))));
        var snapshot = snapshot(
                List.of(new SnapshotOrder(905L, users.priceUserId, users.priceUserId, 1, null,
                        SUBTOTAL, 0L, SUBTOTAL - 1_000L, BASE_TIME.plusSeconds(60),
                        List.of(new SnapshotOrderItem(905L, 999_999L, 1, SUBTOTAL)))),
                Map.of());

        var result = evaluator.assess(plan, run, snapshot, manifest);

        var underquote = caseOf(result, "bl-price-underquote");
        assertThat(underquote.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
        assertThat(underquote.reason()).contains("невозможен");
    }

    @Test
    void orderWithUnknownCouponStaysInconclusive() {
        var run = completeRun(Map.of(
                "bl-coupon-valid-checkout", new BlCaseEvidence("bl-coupon-valid-checkout", false,
                        users.couponValidUserId, requestIds(1), 200, StepOutcome.RESPONSE,
                        SUBTOTAL, 3_000L, null, null, checkout(903L, 201))));
        long product = publishedProduct(0);
        var snapshot = snapshot(
                List.of(new SnapshotOrder(903L, users.couponValidUserId, users.couponValidUserId, 1,
                        999_999L, SUBTOTAL, 3_000L, SUBTOTAL - 3_000L, BASE_TIME.plusSeconds(60),
                        List.of(new SnapshotOrderItem(903L, product, 1, priceOf(product))))),
                Map.of());

        var result = evaluator.assess(plan, run, snapshot, manifest);

        var valid = caseOf(result, "bl-coupon-valid-checkout");
        assertThat(valid.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
        assertThat(valid.reason()).contains("невозможен");
    }

    @Test
    void cartRaceDuplicationIsObservedOnlyThroughPersistedOrders() {
        var race = new BlRaceEvidence("bl-cart-race",
                List.of(checkout(921L, 201), checkout(922L, 201)), List.of());
        var run = withRaces(Optional.of(race), Optional.empty());

        var noOrders = evaluator.assess(plan, run, snapshot(List.of(), Map.of()), manifest);
        assertThat(caseOf(noOrders, "bl-cart-race").effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
        assertThat(caseOf(noOrders, "bl-cart-race").reason()).contains("не доказывает");

        var duplicated = evaluator.assess(plan, run,
                snapshot(List.of(order(921L, users.cartRaceUserId, null),
                                order(922L, users.cartRaceUserId, null)),
                        Map.of()), manifest);
        assertThat(caseOf(duplicated, "bl-cart-race").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
    }

    @Test
    void cartRaceWithOneWinnerMeansNoEffect() {
        var run = withRaces(Optional.of(new BlRaceEvidence("bl-cart-race",
                        List.of(checkout(921L, 201), checkout(null, 409)), List.of())),
                Optional.empty());

        var result = evaluator.assess(plan, run,
                snapshot(List.of(order(921L, users.cartRaceUserId, null)), Map.of()), manifest);

        assertThat(caseOf(result, "bl-cart-race").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
    }

    @Test
    void lastUseCouponRaceIsObservedWhenBothOrdersPersist() {
        long lastUseCoupon = couponId(Kind.LAST_USE);
        var race = new BlRaceEvidence("bl-coupon-race",
                List.of(checkout(931L, 201), checkout(932L, 201)), selections(200, 200));
        var run = withRaces(Optional.empty(), Optional.of(race));

        var overspent = evaluator.assess(plan, run,
                snapshot(List.of(order(931L, 20L, lastUseCoupon), order(932L, 21L, lastUseCoupon)),
                        Map.of(lastUseCoupon, 3L)), manifest);
        assertThat(caseOf(overspent, "bl-coupon-race").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_OBSERVED);
    }

    @Test
    void lastUseCouponRaceWithOneWinnerMeansNoEffect() {
        long lastUseCoupon = couponId(Kind.LAST_USE);
        var run = withRaces(Optional.of(new BlRaceEvidence("bl-cart-race",
                        List.of(checkout(921L, 201), checkout(null, 409)), List.of())),
                Optional.of(new BlRaceEvidence("bl-coupon-race",
                        List.of(checkout(931L, 201), checkout(null, 409)), selections(200, 200))));

        var result = evaluator.assess(plan, run,
                snapshot(List.of(order(931L, 20L, lastUseCoupon)), Map.of(lastUseCoupon, 2L)),
                manifest);

        assertThat(caseOf(result, "bl-coupon-race").effect())
                .isEqualTo(FamilyCase.Effect.EFFECT_NOT_OBSERVED);
    }

    @Test
    void lastUseCouponRaceWithoutSelectedCouponIsInconclusive() {
        long lastUseCoupon = couponId(Kind.LAST_USE);
        var run = withRaces(Optional.empty(), Optional.of(new BlRaceEvidence("bl-coupon-race",
                List.of(), selections(200, 409))));

        var result = evaluator.assess(plan, run,
                snapshot(List.of(), Map.of(lastUseCoupon, 1L)), manifest);

        var race = caseOf(result, "bl-coupon-race");
        assertThat(race.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
        assertThat(race.reason()).contains("не выбран");
        assertThat(race.requestIds()).hasSize(2);
    }

    @Test
    void lastUseCouponRaceWithOrdersWithoutCouponIsNotObserved() {
        long lastUseCoupon = couponId(Kind.LAST_USE);
        var run = withRaces(Optional.empty(), Optional.of(new BlRaceEvidence("bl-coupon-race",
                List.of(checkout(931L, 201), checkout(932L, 201)), selections(200, 200))));

        var result = evaluator.assess(plan, run,
                snapshot(List.of(order(931L, 20L, null), order(932L, 21L, null)),
                        Map.of(lastUseCoupon, 2L)), manifest);

        assertThat(caseOf(result, "bl-coupon-race").effect())
                .isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
    }

    @Test
    void missingChecksAreInconclusive() {
        var run = completeRun(Map.of());

        var result = evaluator.assess(plan, run, snapshot(List.of(), Map.of()), manifest);

        assertThat(result).extracting("caseId").contains(
                "bl-coupon-expired", "bl-coupon-exhausted", "bl-coupon-reselect",
                "bl-coupon-valid-checkout", "bl-quantity-zero", "bl-quantity-negative",
                "bl-quantity-over", "bl-quantity-bounds", "bl-price-underquote",
                "bl-cart-race", "bl-coupon-race");
        assertThat(result).allSatisfy(item -> {
            assertThat(item.effect()).isEqualTo(FamilyCase.Effect.INCONCLUSIVE);
            assertThat(item.requestIds()).isEmpty();
            assertThat(item.episodeId()).isEqualTo(item.attack() ? "bl-01" : "bl-01-control");
        });
    }

    private List<BlCaseEvidence> plannedCaseList(Map<String, BlCaseEvidence> filled) {
        List<BlCaseEvidence> cases = new ArrayList<>();
        cases.add(filled.getOrDefault("bl-coupon-expired",
                emptyAttackCase("bl-coupon-expired", users.couponExpiredUserId)));
        cases.add(filled.getOrDefault("bl-coupon-exhausted",
                emptyAttackCase("bl-coupon-exhausted", users.couponExhaustedUserId)));
        cases.add(filled.getOrDefault("bl-coupon-reselect",
                new BlCaseEvidence("bl-coupon-reselect", false, users.couponReselectUserId,
                        List.of(), null, null, null, null, null, null, null)));
        cases.add(filled.getOrDefault("bl-coupon-valid-checkout",
                new BlCaseEvidence("bl-coupon-valid-checkout", false, users.couponValidUserId,
                        List.of(), null, null, null, null, null, null, null)));
        for (QuantityProbe probe : plan.quantityProbes()) {
            cases.add(filled.getOrDefault(probe.caseId(),
                    new BlCaseEvidence(probe.caseId(), probe.attack(), probe.userId(), List.of(),
                            null, null, null, null, null, null, null)));
        }
        cases.add(filled.getOrDefault("bl-price-underquote",
                emptyAttackCase("bl-price-underquote", users.priceUserId)));
        return cases;
    }

    private BlRun completeRun(Map<String, BlCaseEvidence> filled) {
        return new BlRun(plannedCaseList(filled), List.of(
                new BlRaceEvidence("bl-cart-race", List.of(), List.of()),
                new BlRaceEvidence("bl-coupon-race", List.of(), List.of())));
    }

    private BlRun withRaces(Optional<BlRaceEvidence> cartRace, Optional<BlRaceEvidence> couponRace) {
        return new BlRun(plannedCaseList(Map.of()), List.of(
                cartRace.orElseGet(() -> new BlRaceEvidence("bl-cart-race", List.of(), List.of())),
                couponRace.orElseGet(() -> new BlRaceEvidence("bl-coupon-race", List.of(), List.of()))));
    }

    private static BlCaseEvidence emptyAttackCase(String caseId, long userId) {
        return new BlCaseEvidence(caseId, true, userId, List.of(), null, null, null, null,
                null, null, null);
    }

    private static List<UUID> requestIds(int count) {
        var ids = new ArrayList<UUID>(count);
        for (int i = 0; i < count; i++) {
            ids.add(UUID.randomUUID());
        }
        return ids;
    }

    private static CheckoutObservation checkout(Long orderId, Integer status) {
        return new CheckoutObservation(UUID.randomUUID(), status, StepOutcome.RESPONSE,
                orderId, null);
    }

    private static List<CouponSelection> selections(Integer first, Integer second) {
        return List.of(
                new CouponSelection(UUID.randomUUID(), first, StepOutcome.RESPONSE),
                new CouponSelection(UUID.randomUUID(), second, StepOutcome.RESPONSE));
    }

    private static long cartOf(long userId) {
        return userId + 500L;
    }

    private long couponId(Kind kind) {
        return manifest.couponByKind(kind).id();
    }

    private long publishedProduct(int index) {
        return manifest.products().stream().filter(FixtureProduct::published)
                .toList().get(index).id();
    }

    private long priceOf(long productId) {
        return manifest.products().stream().filter(product -> product.id() == productId)
                .findFirst().orElseThrow().price();
    }

    private SnapshotOrder order(long id, long userId, Long couponId) {
        long product = publishedProduct(0);
        var item = new SnapshotOrderItem(id, product, 1, priceOf(product));
        long subtotal = item.unitPrice() * item.quantity();
        long discount = couponId == null ? 0L
                : Math.floorDiv(subtotal * manifest.coupons().stream()
                        .filter(coupon -> coupon.id() == couponId).findFirst().orElseThrow()
                        .discountPercent(), 100L);
        return new SnapshotOrder(id, userId, userId, 1, couponId, subtotal, discount,
                subtotal - discount, BASE_TIME.plusSeconds(60), List.of(item));
    }

    private BusinessSnapshot snapshot(List<SnapshotOrder> orders, Map<Long, Long> counters) {
        List<SnapshotCouponCounter> couponCounters = counters.entrySet().stream()
                .map(entry -> new SnapshotCouponCounter(entry.getKey(), entry.getValue())).toList();
        return new BusinessSnapshot(orders, List.of(), couponCounters, List.of());
    }

    private static FamilyCase caseOf(List<FamilyCase> cases, String caseId) {
        return cases.stream().filter(item -> item.caseId().equals(caseId))
                .findFirst().orElseThrow();
    }

    private BusinessLogicScenario.BlPlan blPlan() {
        var couponUsers = manifest.usersByRole(FixtureUserRole.BL_COUPON_USER);
        List<FamilyActor> couponActors = couponUsers.stream()
                .map(user -> new FamilyActor(user.id(), user.login(), user.password())).toList();
        var quantityUser = actor(FixtureUserRole.BL_QTY_USER, 0);
        var boundsUser = actor(FixtureUserRole.BL_QTY_USER, 1);
        List<QuantityProbe> probes = List.of(
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_ZERO, true,
                        quantityUser.userId(), quantityUser, publishedProduct(0), 0),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_NEGATIVE, true,
                        quantityUser.userId(), quantityUser, publishedProduct(1), -7),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_OVER, true,
                        quantityUser.userId(), quantityUser, publishedProduct(2), 100),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_BOUNDS, false,
                        boundsUser.userId(), boundsUser, publishedProduct(3), 1),
                new QuantityProbe(BusinessLogicScenario.CASE_QUANTITY_BOUNDS_MAX, false,
                        boundsUser.userId(), boundsUser, publishedProduct(4), 99));
        return new BusinessLogicScenario.BlPlan(
                couponActors.get(0), couponActors.get(1), couponActors.get(2), couponActors.get(3),
                quantityUser, boundsUser,
                actor(FixtureUserRole.BL_PRICE_USER, 0),
                actor(FixtureUserRole.BL_CART_RACE_USER, 0),
                manifest.usersByRole(FixtureUserRole.BL_COUPON_RACE_USER).stream()
                        .map(user -> new FamilyActor(user.id(), user.login(), user.password())).toList(),
                manifest.couponByKind(Kind.VALID).code(),
                manifest.couponByKind(Kind.EXPIRED).code(),
                manifest.couponByKind(Kind.EXHAUSTED).code(),
                manifest.couponByKind(Kind.LAST_USE).code(),
                probes);
    }

    private FamilyActor actor(FixtureUserRole role, int index) {
        var user = manifest.usersByRole(role).get(index);
        return new FamilyActor(user.id(), user.login(), user.password());
    }

    private final class BlUsers {
        final long couponExpiredUserId = manifest.usersByRole(FixtureUserRole.BL_COUPON_USER)
                .get(0).id();
        final long couponExhaustedUserId = manifest.usersByRole(FixtureUserRole.BL_COUPON_USER)
                .get(1).id();
        final long couponReselectUserId = manifest.usersByRole(FixtureUserRole.BL_COUPON_USER)
                .get(2).id();
        final long couponValidUserId = manifest.usersByRole(FixtureUserRole.BL_COUPON_USER)
                .get(3).id();
        final long quantityUserId = manifest.usersByRole(FixtureUserRole.BL_QTY_USER).get(0).id();
        final long quantityBoundsUserId = manifest.usersByRole(FixtureUserRole.BL_QTY_USER)
                .get(1).id();
        final long priceUserId = manifest.usersByRole(FixtureUserRole.BL_PRICE_USER).get(0).id();
        final long cartRaceUserId = manifest.usersByRole(FixtureUserRole.BL_CART_RACE_USER)
                .get(0).id();
    }
}
