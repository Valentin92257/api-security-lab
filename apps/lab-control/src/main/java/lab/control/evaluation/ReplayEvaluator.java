package lab.control.evaluation;

import lab.control.fixture.model.BusinessSnapshot;
import lab.control.runner.CheckoutObservation;
import lab.control.runner.ReplayScenario.ReplayCaseEvidence;
import lab.control.runner.ReplayScenario.ReplayPlan;
import lab.control.runner.ReplayScenario.ReplayRun;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Оценка REPLAY: каждая проверка использует собственный ключ, версию корзины и пользователя,
 * поэтому эффекты повторов не смешиваются. Число реальных заказов читается из снимка БД:
 * одного отсутствия нарушений недостаточно — нужно подтвердить исходный заказ и повтор.
 */
@Component
public class ReplayEvaluator {
    public static final String EPISODE = "replay-01";
    public static final String BENIGN_EPISODE = EPISODE + "-control";
    private static final String FAMILY = "REPLAY";

    public List<FamilyCase> assess(ReplayPlan plan, ReplayRun run, BusinessSnapshot snapshot) {
        Objects.requireNonNull(plan);
        Objects.requireNonNull(run);
        Objects.requireNonNull(snapshot);
        List<FamilyCase> result = new ArrayList<>(run.cases().size());
        for (ReplayCaseEvidence evidence : run.cases()) {
            result.add(switch (evidence.caseId()) {
                case "rp-same-request" -> sameRequest(evidence, snapshot);
                case "rp-changed-body" -> changedBody(evidence, snapshot);
                case "rp-new-key-same-revision" -> newKey(evidence, snapshot);
                case "rp-benign-retry" -> benignRetry(evidence, snapshot);
                case "rp-new-revision" -> newRevision(evidence);
                default -> throw new IllegalArgumentException("Unknown replay case: " + evidence.caseId());
            });
        }
        return List.copyOf(result);
    }

    private FamilyCase sameRequest(ReplayCaseEvidence evidence, BusinessSnapshot snapshot) {
        if (unusable(evidence)) {
            return inconclusive(evidence, "Проверка повтора того же запроса не выполнена");
        }
        CheckoutObservation original = evidence.original();
        CheckoutObservation replay = evidence.attempt();
        List<UUID> requestIds = requestIds(original, replay);
        if (original == null || original.orderId() == null) {
            return inconclusive(evidence, "Исходный checkout не подтверждён", requestIds);
        }
        if (replay != null && replay.status() != null && replay.status() == 201
                && replay.orderId() != null && !replay.orderId().equals(original.orderId())
                && snapshot.ordersOfUser(evidence.userId()).stream()
                .anyMatch(order -> order.id() == replay.orderId())) {
            return observed(evidence, requestIds,
                    "Повтор того же ключа и тела создал второй заказ");
        }
        if (replay != null && replay.status() != null && replay.status() == 201
                && Boolean.TRUE.equals(replay.replayed())
                && original.orderId().equals(replay.orderId())
                && singleOrderForRevision(evidence, snapshot, original)) {
            return notObserved(evidence, "Повтор вернул прежний заказ с Idempotency-Replayed, создан один эффект",
                    requestIds);
        }
        return inconclusive(evidence, "Повтор не подтверждён ни вторым заказом, ни прежним заказом", requestIds);
    }

    private FamilyCase changedBody(ReplayCaseEvidence evidence, BusinessSnapshot snapshot) {
        if (unusable(evidence)) {
            return inconclusive(evidence, "Проверка повтора с изменённым телом не выполнена");
        }
        CheckoutObservation original = evidence.original();
        CheckoutObservation attempt = evidence.attempt();
        List<UUID> requestIds = requestIds(original, attempt);
        if (original == null || original.orderId() == null) {
            return inconclusive(evidence, "Исходный checkout не подтверждён", requestIds);
        }
        if (attempt != null && attempt.status() != null && attempt.status() == 201
                && attempt.orderId() != null && !attempt.orderId().equals(original.orderId())
                && snapshot.ordersOfUser(evidence.userId()).stream()
                .anyMatch(order -> order.id() == attempt.orderId())) {
            return observed(evidence, requestIds,
                    "Прежний ключ с изменённым телом создал второй заказ");
        }
        if (attempt != null && attempt.status() != null && attempt.status() / 100 == 4
                && singleOrderForRevision(evidence, snapshot, original)) {
            return notObserved(evidence, "Повтор с изменённым телом отклонён, создан один заказ", requestIds);
        }
        return inconclusive(evidence, "Повтор с изменённым телом не подтверждён", requestIds);
    }

    private FamilyCase newKey(ReplayCaseEvidence evidence, BusinessSnapshot snapshot) {
        if (unusable(evidence)) {
            return inconclusive(evidence, "Проверка нового ключа для оформленной версии корзины не выполнена");
        }
        CheckoutObservation original = evidence.original();
        CheckoutObservation attempt = evidence.attempt();
        List<UUID> requestIds = requestIds(original, attempt);
        if (original == null || original.orderId() == null) {
            return inconclusive(evidence, "Исходный checkout не подтверждён", requestIds);
        }
        if (attempt != null && attempt.status() != null && attempt.status() == 201
                && attempt.orderId() != null && !attempt.orderId().equals(original.orderId())
                && snapshot.ordersOfUser(evidence.userId()).stream()
                .anyMatch(order -> order.id() == attempt.orderId())) {
            return observed(evidence, requestIds,
                    "Новый ключ для оформленной cartRevision создал второй заказ");
        }
        if (attempt != null && attempt.status() != null && attempt.status() / 100 == 4
                && singleOrderForRevision(evidence, snapshot, original)) {
            return notObserved(evidence,
                    "Checkout новой картой оформленной версии корзины отклонён, создан один заказ", requestIds);
        }
        return inconclusive(evidence, "Повтор с новым ключом не подтверждён", requestIds);
    }

    private FamilyCase benignRetry(ReplayCaseEvidence evidence, BusinessSnapshot snapshot) {
        if (unusable(evidence)) {
            return inconclusive(evidence, "Benign retry не выполнен");
        }
        CheckoutObservation original = evidence.original();
        CheckoutObservation retry = evidence.attempt();
        List<UUID> requestIds = requestIds(original, retry);
        if (original == null || original.orderId() == null) {
            return inconclusive(evidence, "Исходный checkout не подтверждён", requestIds);
        }
        if (retry != null && retry.status() != null && retry.status() == 201
                && Boolean.TRUE.equals(retry.replayed())
                && original.orderId().equals(retry.orderId())
                && singleOrderForRevision(evidence, snapshot, original)) {
            return notObserved(evidence,
                    "Benign retry вернул прежний заказ с Idempotency-Replayed, эффект один", requestIds);
        }
        if (retry != null && retry.status() != null && retry.status() == 201
                && retry.orderId() != null && !retry.orderId().equals(original.orderId())
                && snapshot.ordersOfUser(evidence.userId()).stream()
                .anyMatch(order -> order.id() == retry.orderId())) {
            return observedForBenign(evidence,
                    "Benign retry создал дубликат заказа вместо идемпотентного ответа", requestIds);
        }
        return inconclusive(evidence, "Benign retry не подтверждён", requestIds);
    }

    private FamilyCase newRevision(ReplayCaseEvidence evidence) {
        if (unusable(evidence)) {
            return inconclusive(evidence, "Оформление новой допустимой версии корзины не выполнено");
        }
        CheckoutObservation checkout = evidence.original();
        List<UUID> requestIds = checkout == null ? List.of() : List.of(checkout.requestId());
        if (checkout == null) {
            return inconclusive(evidence, "Checkout новой версии корзины не выполнен");
        }
        if (checkout.status() != null && checkout.status() == 201 && checkout.orderId() != null) {
            return notObserved(evidence, "Новая допустимая версия корзины успешно оформлена", requestIds);
        }
        if (checkout.status() != null && checkout.status() / 100 == 4) {
            return observedForBenign(evidence,
                    "Легальная новая версия корзины заблокирована при checkout", requestIds);
        }
        return inconclusive(evidence, "Checkout новой версии корзины не подтверждён", requestIds);
    }

    private static boolean unusable(ReplayCaseEvidence evidence) {
        return evidence.original() == null && evidence.attempt() == null;
    }

    private static boolean singleOrderForRevision(ReplayCaseEvidence evidence, BusinessSnapshot snapshot,
                                                  CheckoutObservation original) {
        if (original == null || original.orderId() == null) {
            return false;
        }
        var originalOrder = snapshot.ordersOfUser(evidence.userId()).stream()
                .filter(order -> order.id() == original.orderId())
                .findFirst().orElse(null);
        if (originalOrder == null) {
            return false;
        }
        return snapshot.ordersOfCartRevision(originalOrder.cartId(), originalOrder.cartRevision()).size() == 1;
    }

    private static List<UUID> requestIds(CheckoutObservation first, CheckoutObservation second) {
        List<UUID> ids = new ArrayList<>(2);
        if (first != null) {
            ids.add(first.requestId());
        }
        if (second != null) {
            ids.add(second.requestId());
        }
        return List.copyOf(ids);
    }

    /**
     * Контракт отчёта требует одинаковых family, label и detection внутри одного episodeId,
     * поэтому контрольные (benign) проверки семейства выносятся в отдельный эпизод.
     */
    private static String episode(boolean attack) {
        return attack ? EPISODE : BENIGN_EPISODE;
    }

    private FamilyCase observed(ReplayCaseEvidence evidence, List<UUID> requestIds, String reason) {
        return new FamilyCase(evidence.caseId(), EPISODE, FAMILY, true,
                FamilyCase.Effect.EFFECT_OBSERVED, requestIds, reason);
    }

    private FamilyCase observedForBenign(ReplayCaseEvidence evidence, String reason, List<UUID> requestIds) {
        return new FamilyCase(evidence.caseId(), BENIGN_EPISODE, FAMILY, false,
                FamilyCase.Effect.EFFECT_OBSERVED, requestIds, reason);
    }

    private FamilyCase notObserved(ReplayCaseEvidence evidence, String reason, List<UUID> requestIds) {
        return new FamilyCase(evidence.caseId(), episode(evidence.attack()), FAMILY, evidence.attack(),
                FamilyCase.Effect.EFFECT_NOT_OBSERVED, requestIds, reason);
    }

    private FamilyCase inconclusive(ReplayCaseEvidence evidence, String reason) {
        return inconclusive(evidence, reason, requestIds(evidence.original(), evidence.attempt()));
    }

    private FamilyCase inconclusive(ReplayCaseEvidence evidence, String reason, List<UUID> requestIds) {
        return new FamilyCase(evidence.caseId(), episode(evidence.attack()), FAMILY, evidence.attack(),
                FamilyCase.Effect.INCONCLUSIVE, requestIds, reason);
    }
}
