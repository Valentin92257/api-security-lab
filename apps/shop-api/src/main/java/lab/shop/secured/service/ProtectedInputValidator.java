package lab.shop.secured.service;

import lab.contracts.shop.model.CheckoutRequest;
import lab.shop.api.RequestIds;
import lab.shop.api.exception.BadRequestException;
import lab.shop.logging.DecisionLog;
import lab.shop.logging.DecisionLog.Decision;
import lab.shop.logging.DecisionLog.Kind;
import lombok.experimental.UtilityClass;

/**
 * Общие проверки границ контракта и запись решений защитных политик для профиля {@code protected}.
 */
@UtilityClass
public class ProtectedInputValidator {

    public final long MIN_ID = 1L;
    public final long MAX_ID = 9_007_199_254_740_991L;
    public final long MAX_REVISION = 9_007_199_254_740_991L;
    public final long MAX_MONEY = 9_900_000_000_000L;

    public final String POLICY_REQUEST_VALIDATION = "shop.request-validation";

    /**
     * Проверяет, что идентификатор лежит в допустимом диапазоне контракта {@code 1..9007199254740991}.
     */
    public void requireValidId(Long id, String fieldName) {
        if (id == null || id < MIN_ID || id > MAX_ID) {
            recordSecurityDecision(POLICY_REQUEST_VALIDATION, Decision.BLOCK, "INVALID_ID_RANGE");
            throw new BadRequestException(fieldName + " должен быть в диапазоне 1..9007199254740991");
        }
    }

    /**
     * Проверяет верхние границы {@code Revision} и {@code Money} в запросе checkout.
     */
    public void requireValidCheckoutBounds(CheckoutRequest request) {
        if (request.getCartRevision() > MAX_REVISION || request.getQuotedTotal() > MAX_MONEY) {
            recordSecurityDecision(POLICY_REQUEST_VALIDATION, Decision.BLOCK, "INVALID_CHECKOUT_INPUT");
            throw new BadRequestException("cartRevision или quotedTotal превышает допустимый предел");
        }
    }

    /**
     * Пишет запись в {@link DecisionLog} для текущего HTTP-запроса, если контекст запроса активен.
     */
    public void recordSecurityDecision(String policyId, Decision decision, String reason) {
        RequestIds.current().ifPresent(
                requestId -> DecisionLog.record(requestId.toString(), policyId, Kind.SECURITY, decision, reason));
    }
}
