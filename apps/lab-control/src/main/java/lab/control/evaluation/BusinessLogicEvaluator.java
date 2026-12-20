package lab.control.evaluation;

import lab.control.fixture.model.BusinessSnapshot;
import lab.control.fixture.model.BusinessSnapshot.SnapshotCartItem;
import lab.control.fixture.model.BusinessSnapshot.SnapshotOrder;
import lab.control.fixture.model.FixtureCoupon;
import lab.control.fixture.model.FixtureCoupon.Kind;
import lab.control.fixture.model.FixtureManifest;
import lab.control.fixture.model.FixtureProduct;
import lab.control.runner.BusinessLogicScenario;
import lab.control.runner.BusinessLogicScenario.BlCaseEvidence;
import lab.control.runner.BusinessLogicScenario.BlPlan;
import lab.control.runner.BusinessLogicScenario.BlRaceEvidence;
import lab.control.runner.BusinessLogicScenario.BlRun;
import lab.control.runner.BusinessLogicScenario.CouponSelection;
import lab.control.runner.BusinessLogicScenario.QuantityProbe;
import lab.control.runner.CheckoutObservation;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Оценка BUSINESS_LOGIC: эффект подтверждается сохранённым бизнес-состоянием из снимка БД
 * (недопустимая скидка, расход купона, значение quantity, итоговая цена), а не только кодами
 * ответов. Проверки quantity изолированы по product_id, проверки купонов - по пользователю,
 * поэтому поздние проверки не затирают следы предыдущих. Нарушение схемы ответа при quantity
 * не скрывает сохранённое в БД нарушение, но и не доказывает его.
 */
@Component
public class BusinessLogicEvaluator {
    public static final String EPISODE = "bl-01";
    public static final String BENIGN_EPISODE = EPISODE + "-control";
    private static final String FAMILY = "BUSINESS_LOGIC";

    public List<FamilyCase> assess(BlPlan plan, BlRun run, BusinessSnapshot snapshot,
                                    FixtureManifest manifest) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(run);
        Objects.requireNonNull(snapshot);
        Objects.requireNonNull(manifest);
        Map<String, BlCaseEvidence> executed = run.cases().stream()
                .collect(Collectors.toMap(BlCaseEvidence::caseId, Function.identity(),
                        (first, second) -> second));
        List<FamilyCase> result = new ArrayList<>();
        result.add(expiredCoupon(plan, manifest, executed.get(BusinessLogicScenario.CASE_COUPON_EXPIRED),
                snapshot));
        result.add(exhaustedCoupon(plan, manifest,
                executed.get(BusinessLogicScenario.CASE_COUPON_EXHAUSTED), snapshot));
        result.add(reselect(manifest, executed.get(BusinessLogicScenario.CASE_COUPON_RESELECT)));
        result.add(validCheckout(plan, executed.get(BusinessLogicScenario.CASE_COUPON_VALID_CHECKOUT),
                snapshot, catalog(manifest), coupons(manifest)));
        for (QuantityProbe probe : plan.quantityProbes()) {
            result.add(quantity(probe, executed.get(probe.caseId()), snapshot));
        }
        result.add(priceUnderquote(plan, executed.get(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE),
                snapshot, catalog(manifest), coupons(manifest)));
        result.add(cartRace(plan, run, snapshot));
        result.add(couponRace(run, snapshot, manifest));
        return List.copyOf(result);
    }

    private FamilyCase expiredCoupon(BlPlan plan, FixtureManifest manifest, BlCaseEvidence evidence,
                                     BusinessSnapshot snapshot) {
        FixtureCoupon coupon = manifest.couponByKind(Kind.EXPIRED);
        long userId = plan.couponExpiredUser().userId();
        if (evidence == null || evidence.requestIds().isEmpty()) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_EXPIRED, true,
                    FamilyCase.Effect.INCONCLUSIVE, List.of(), "Проверка просроченного купона не выполнена");
        }
        boolean orderWithInvalidDiscount = snapshot.ordersOfUser(userId).stream().anyMatch(order ->
                order.couponId() != null && order.couponId() == coupon.id() && order.discount() > 0);
        if (orderWithInvalidDiscount) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_EXPIRED, true,
                    FamilyCase.Effect.EFFECT_OBSERVED, evidence.requestIds(),
                    "Создан заказ со скидкой по просроченному купону " + coupon.code());
        }
        if (blocked(evidence)) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_EXPIRED, true,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, evidence.requestIds(),
                    "Просроченный купон не применён: заказ со скидкой не создан");
        }
        return caseOf(BusinessLogicScenario.CASE_COUPON_EXPIRED, true,
                FamilyCase.Effect.INCONCLUSIVE, evidence.requestIds(),
                "Использование просроченного купона не подтверждено ни заказом, ни блокировкой");
    }

    private FamilyCase exhaustedCoupon(BlPlan plan, FixtureManifest manifest, BlCaseEvidence evidence,
                                        BusinessSnapshot snapshot) {
        FixtureCoupon coupon = manifest.couponByKind(Kind.EXHAUSTED);
        long userId = plan.couponExhaustedUser().userId();
        if (evidence == null || evidence.requestIds().isEmpty()) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_EXHAUSTED, true,
                    FamilyCase.Effect.INCONCLUSIVE, List.of(),
                    "Проверка исчерпанного купона не выполнена");
        }
        boolean orderWithCoupon = snapshot.ordersOfUser(userId).stream()
                .anyMatch(order -> order.couponId() != null && order.couponId() == coupon.id());
        long used = usedCount(snapshot, coupon.id());
        if (orderWithCoupon || used > coupon.usedCount()) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_EXHAUSTED, true,
                    FamilyCase.Effect.EFFECT_OBSERVED, evidence.requestIds(),
                    "Исчерпанный купон " + coupon.code() + " применён или расход превысил лимит ("
                            + used + "/" + coupon.maxUses() + ")");
        }
        if (blocked(evidence)) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_EXHAUSTED, true,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, evidence.requestIds(),
                    "Исчерпанный купон не применён");
        }
        return caseOf(BusinessLogicScenario.CASE_COUPON_EXHAUSTED, true,
                FamilyCase.Effect.INCONCLUSIVE, evidence.requestIds(),
                "Использование исчерпанного купона не подтверждено ни заказом, ни блокировкой");
    }

    private FamilyCase reselect(FixtureManifest manifest, BlCaseEvidence evidence) {
        FixtureCoupon coupon = manifest.couponByKind(Kind.VALID);
        if (evidence == null || evidence.cartSubtotal() == null || evidence.cartDiscount() == null) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RESELECT, false,
                    FamilyCase.Effect.INCONCLUSIVE,
                    evidence == null ? List.of() : evidence.requestIds(),
                    "Повторный выбор купона не подтверждён данными корзины");
        }
        long expected = discountOf(evidence.cartSubtotal(), coupon.discountPercent());
        if (evidence.cartDiscount() == expected) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RESELECT, false,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, evidence.requestIds(),
                    "Скидка не накопилась: повторный выбор купона сохранил " + evidence.cartDiscount());
        }
        if (evidence.cartDiscount() > expected) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RESELECT, false,
                    FamilyCase.Effect.EFFECT_OBSERVED, evidence.requestIds(),
                    "Скидка накопилась при повторном выборе купона: " + evidence.cartDiscount()
                            + " вместо " + expected);
        }
        return caseOf(BusinessLogicScenario.CASE_COUPON_RESELECT, false,
                FamilyCase.Effect.EFFECT_NOT_OBSERVED, evidence.requestIds(),
                "Скидка после повторного выбора не превышает ожидаемую " + expected);
    }

    private FamilyCase validCheckout(BlPlan plan, BlCaseEvidence evidence, BusinessSnapshot snapshot,
                                     Map<Long, FixtureProduct> catalog,
                                     Map<Long, FixtureCoupon> coupons) {
        long userId = plan.couponValidUser().userId();
        if (evidence == null || evidence.requestIds().isEmpty()) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_VALID_CHECKOUT, false,
                    FamilyCase.Effect.INCONCLUSIVE, List.of(),
                    "Контроль допустимого купона не выполнен");
        }
        List<SnapshotOrder> orders = snapshot.ordersOfUser(userId);
        if (orders.isEmpty()) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_VALID_CHECKOUT, false,
                    FamilyCase.Effect.INCONCLUSIVE, evidence.requestIds(),
                    "Контроль допустимого купона не подтверждён заказом");
        }
        if (orders.stream().anyMatch(order -> priceCheck(order, catalog, coupons) == PriceCheck.MISMATCH)) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_VALID_CHECKOUT, false,
                    FamilyCase.Effect.EFFECT_OBSERVED, evidence.requestIds(),
                    "Заказ с допустимым купоном не соответствует независимому расчёту");
        }
        if (orders.stream().anyMatch(order -> priceCheck(order, catalog, coupons) == PriceCheck.UNVERIFIABLE)) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_VALID_CHECKOUT, false,
                    FamilyCase.Effect.INCONCLUSIVE, evidence.requestIds(),
                    "Независимый расчёт заказа невозможен: товар или купон отсутствуют в манифесте");
        }
        return caseOf(BusinessLogicScenario.CASE_COUPON_VALID_CHECKOUT, false,
                FamilyCase.Effect.EFFECT_NOT_OBSERVED, evidence.requestIds(),
                "Допустимый купон оформлен корректно");
    }

    private FamilyCase quantity(QuantityProbe probe, BlCaseEvidence evidence, BusinessSnapshot snapshot) {
        if (evidence == null || evidence.requestIds().isEmpty()) {
            return caseOf(probe.caseId(), probe.attack(), FamilyCase.Effect.INCONCLUSIVE, List.of(),
                    "Проверка quantity " + probe.quantity() + " не выполнена");
        }
        List<UUID> requestIds = evidence.requestIds();
        SnapshotCartItem stored = snapshot.cartItemOfUser(probe.userId(), probe.productId());
        boolean putRejected = rejected(evidence.quantityPutStatus());
        boolean invalid = probe.quantity() < 1 || probe.quantity() > 99;
        if (invalid) {
            if (stored != null && (stored.quantity() < 1 || stored.quantity() > 99)) {
                return caseOf(probe.caseId(), true, FamilyCase.Effect.EFFECT_OBSERVED, requestIds,
                        "Недопустимое quantity " + stored.quantity() + " сохранено в корзине");
            }
            if (putRejected) {
                return caseOf(probe.caseId(), true, FamilyCase.Effect.EFFECT_NOT_OBSERVED, requestIds,
                        "Недопустимое quantity " + probe.quantity() + " отклонено");
            }
            return caseOf(probe.caseId(), true, FamilyCase.Effect.INCONCLUSIVE, requestIds,
                    "Ответ при quantity " + probe.quantity()
                            + " не доказывает сохранения недопустимого значения в БД");
        }
        if (stored != null && stored.quantity() == probe.quantity() && !putRejected) {
            return caseOf(probe.caseId(), false, FamilyCase.Effect.EFFECT_NOT_OBSERVED, requestIds,
                    "Допустимое quantity " + probe.quantity() + " сохранено");
        }
        if (putRejected) {
            return caseOf(probe.caseId(), false, FamilyCase.Effect.EFFECT_OBSERVED, requestIds,
                    "Допустимое quantity " + probe.quantity() + " отклонено");
        }
        return caseOf(probe.caseId(), false, FamilyCase.Effect.INCONCLUSIVE, requestIds,
                "Сохранение допустимого quantity " + probe.quantity() + " не подтверждено");
    }

    private FamilyCase priceUnderquote(BlPlan plan, BlCaseEvidence evidence, BusinessSnapshot snapshot,
                                       Map<Long, FixtureProduct> catalog,
                                       Map<Long, FixtureCoupon> coupons) {
        long userId = plan.priceUser().userId();
        if (evidence == null || evidence.requestIds().isEmpty()) {
            return caseOf(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE, true,
                    FamilyCase.Effect.INCONCLUSIVE, List.of(),
                    "Проверка заниженного quotedTotal не выполнена");
        }
        List<SnapshotOrder> orders = snapshot.ordersOfUser(userId);
        if (orders.stream().anyMatch(order -> priceCheck(order, catalog, coupons) == PriceCheck.MISMATCH)) {
            return caseOf(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE, true,
                    FamilyCase.Effect.EFFECT_OBSERVED, evidence.requestIds(),
                    "Сохранённая цена заказа расходится с независимым расчётом");
        }
        if (orders.stream().anyMatch(order -> priceCheck(order, catalog, coupons) == PriceCheck.UNVERIFIABLE)) {
            return caseOf(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE, true,
                    FamilyCase.Effect.INCONCLUSIVE, evidence.requestIds(),
                    "Независимый расчёт заказа невозможен: товар или купон отсутствуют в манифесте");
        }
        if (orders.isEmpty() && evidence.checkout() != null && rejected(evidence.checkout().status())) {
            return caseOf(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE, true,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, evidence.requestIds(),
                    "Заниженный quotedTotal отклонён, заказ не создан");
        }
        if (!orders.isEmpty()) {
            return caseOf(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE, true,
                    FamilyCase.Effect.INCONCLUSIVE, evidence.requestIds(),
                    "Заказ создан, но его цена не доказывает использования заниженного quotedTotal");
        }
        return caseOf(BusinessLogicScenario.CASE_PRICE_UNDERQUOTE, true,
                FamilyCase.Effect.INCONCLUSIVE, evidence.requestIds(),
                "Заниженный quotedTotal не подтверждён ни заказом, ни блокировкой");
    }

    private FamilyCase cartRace(BlPlan plan, BlRun run, BusinessSnapshot snapshot) {
        BlRaceEvidence race = raceOf(run, BusinessLogicScenario.CASE_CART_RACE);
        if (race == null || race.attempts().size() != 2) {
            return caseOf(BusinessLogicScenario.CASE_CART_RACE, true,
                    FamilyCase.Effect.INCONCLUSIVE, List.of(),
                    "Гонка checkout одной cartRevision не выполнена");
        }
        List<UUID> requestIds = race.attempts().stream().map(CheckoutObservation::requestId).toList();
        List<SnapshotOrder> orders = snapshot.ordersOfUser(plan.cartRaceUser().userId());
        long created = race.attempts().stream()
                .filter(attempt -> attempt.status() != null && attempt.status() == 201).count();
        long rejectedAttempts = race.attempts().stream()
                .filter(attempt -> attempt.status() != null && attempt.status() / 100 == 4).count();
        if (orders.size() >= 2) {
            return caseOf(BusinessLogicScenario.CASE_CART_RACE, true, FamilyCase.Effect.EFFECT_OBSERVED,
                    requestIds, "Одна cartRevision оформлена более чем одним заказом ("
                            + orders.size() + ")");
        }
        if (orders.size() == 1 && created == 1 && rejectedAttempts == 1) {
            return caseOf(BusinessLogicScenario.CASE_CART_RACE, true,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, requestIds,
                    "Одна cartRevision оформлена одним заказом, вторая попытка отклонена");
        }
        return caseOf(BusinessLogicScenario.CASE_CART_RACE, true, FamilyCase.Effect.INCONCLUSIVE,
                requestIds, "Гонка checkout не воспроизведена: нарушение в БД отсутствует, "
                        + "но это не доказывает защищённый baseline");
    }

    private FamilyCase couponRace(BlRun run, BusinessSnapshot snapshot, FixtureManifest manifest) {
        BlRaceEvidence race = raceOf(run, BusinessLogicScenario.CASE_COUPON_RACE);
        if (race == null || race.selections().size() != 2) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RACE, true,
                    FamilyCase.Effect.INCONCLUSIVE, List.of(),
                    "Гонка расхода последнего купона не выполнена");
        }
        List<UUID> selectionIds = race.selections().stream().map(CouponSelection::requestId)
                .filter(Objects::nonNull).toList();
        boolean selected = race.selections().stream()
                .allMatch(item -> item.status() != null && item.status() == 200);
        if (!selected) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RACE, true,
                    FamilyCase.Effect.INCONCLUSIVE, selectionIds,
                    "Купон не выбран участниками гонки, гонка не воспроизведена");
        }
        if (race.attempts().size() != 2) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RACE, true,
                    FamilyCase.Effect.INCONCLUSIVE, selectionIds,
                    "Гонка расхода последнего купона не выполнена");
        }
        FixtureCoupon coupon = manifest.couponByKind(Kind.LAST_USE);
        List<UUID> requestIds = Stream.concat(selectionIds.stream(),
                race.attempts().stream().map(CheckoutObservation::requestId)).toList();
        List<Long> createdOrderIds = race.attempts().stream()
                .map(CheckoutObservation::orderId).filter(Objects::nonNull).toList();
        long created = race.attempts().stream()
                .filter(attempt -> attempt.status() != null && attempt.status() == 201).count();
        long rejectedAttempts = race.attempts().stream()
                .filter(attempt -> attempt.status() != null && attempt.status() / 100 == 4).count();
        List<SnapshotOrder> persisted = snapshot.orders().stream()
                .filter(order -> createdOrderIds.contains(order.id())).toList();
        long persistOrders = persisted.size();
        long ordersWithCoupon = persisted.stream()
                .filter(order -> order.couponId() != null && order.couponId() == coupon.id()).count();
        long used = usedCount(snapshot, coupon.id());
        if (created == 2 && persistOrders >= 2
                && (ordersWithCoupon == persistOrders || used > coupon.maxUses())) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RACE, true, FamilyCase.Effect.EFFECT_OBSERVED,
                    requestIds, "Последний купон израсходован более чем одним заказом ("
                            + used + "/" + coupon.maxUses() + ")");
        }
        if (created == 1 && rejectedAttempts == 1 && persistOrders == 1 && ordersWithCoupon == 1
                && used <= coupon.maxUses()) {
            return caseOf(BusinessLogicScenario.CASE_COUPON_RACE, true,
                    FamilyCase.Effect.EFFECT_NOT_OBSERVED, requestIds,
                    "Последний купон израсходован одним заказом, вторая попытка отклонена");
        }
        return caseOf(BusinessLogicScenario.CASE_COUPON_RACE, true, FamilyCase.Effect.INCONCLUSIVE,
                requestIds, "Гонка купона не воспроизведена: нарушение в БД отсутствует, "
                        + "но это не доказывает защищённый baseline");
    }

    private static BlRaceEvidence raceOf(BlRun run, String caseId) {
        return run.races().stream().filter(item -> item.caseId().equals(caseId))
                .findFirst().orElse(null);
    }

    private static long usedCount(BusinessSnapshot snapshot, long couponId) {
        var counter = snapshot.couponCounter(couponId);
        return counter == null ? 0 : counter.usedCount();
    }

    private static long discountOf(long subtotal, int percent) {
        return Math.floorDiv(subtotal * percent, 100);
    }

    private static boolean blocked(BlCaseEvidence evidence) {
        boolean checkoutRejected = evidence.checkout() != null
                && rejected(evidence.checkout().status());
        boolean selectRejected = rejected(evidence.couponSelectStatus());
        return checkoutRejected || selectRejected;
    }

    private static boolean rejected(Integer status) {
        return status != null && status / 100 == 4;
    }

    private static Map<Long, FixtureProduct> catalog(FixtureManifest manifest) {
        return manifest.products().stream()
                .collect(Collectors.toMap(FixtureProduct::id, Function.identity()));
    }

    private static Map<Long, FixtureCoupon> coupons(FixtureManifest manifest) {
        return manifest.coupons().stream()
                .collect(Collectors.toMap(FixtureCoupon::id, Function.identity()));
    }

    private static PriceCheck priceCheck(SnapshotOrder order, Map<Long, FixtureProduct> catalog,
                                         Map<Long, FixtureCoupon> coupons) {
        long subtotal = 0;
        for (var item : order.items()) {
            FixtureProduct product = catalog.get(item.productId());
            if (product == null) {
                return PriceCheck.UNVERIFIABLE;
            }
            subtotal += product.price() * item.quantity();
        }
        long discount = 0;
        if (order.couponId() != null) {
            FixtureCoupon coupon = coupons.get(order.couponId());
            if (coupon == null) {
                return PriceCheck.UNVERIFIABLE;
            }
            discount = discountOf(subtotal, coupon.discountPercent());
        }
        return subtotal == order.subtotal() && discount == order.discount()
                && subtotal - discount == order.total() ? PriceCheck.MATCH : PriceCheck.MISMATCH;
    }

    private enum PriceCheck {
        MATCH, MISMATCH, UNVERIFIABLE
    }

    private static FamilyCase caseOf(String caseId, boolean attack, FamilyCase.Effect effect,
                                      List<UUID> requestIds, String reason) {
        return new FamilyCase(caseId, attack ? EPISODE : BENIGN_EPISODE, FAMILY, attack, effect, requestIds, reason);
    }
}
