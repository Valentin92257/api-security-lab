package lab.shop.secured;

import lab.shop.api.OrderFlowIntegrationTest;
import lab.shop.application.model.NewOrder;
import lab.shop.application.repository.CartRepository;
import lab.shop.application.repository.OrderRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

@ActiveProfiles("protected")
class ProtectedOrderFlowIntegrationTest extends OrderFlowIntegrationTest {

    @MockitoSpyBean
    private OrderRepository orderRepository;

    @MockitoSpyBean
    private CartRepository cartRepository;

    @AfterEach
    void resetRepositorySpies() {
        reset(orderRepository, cartRepository);
    }

    @Override
    protected boolean isProtected() {
        return true;
    }

    @Test
    @DisplayName("Protected: границы Id, длина q (120 vs 121), неизвестные/дублирующиеся query и буквальные %, _, '")
    void protectedRequestValidationAndSearchBoundaries() throws Exception {
        Account user = registerAndLogin();
        long percentId = insertProduct("Discount 50% marker", "Literal percent", 700, true);
        long underscoreId = insertProduct("Under_score item", "Literal underscore", 800, true);
        long apostropheId = insertProduct("O'Reilly Book", "Literal apostrophe", 900, true);

        // Диапазон Id: 0, -1 и 9007199254740992 возвращают 400
        assertThat(get("/users/0", user.token()).statusCode()).isEqualTo(400);
        assertThat(get("/users/-1", user.token()).statusCode()).isEqualTo(400);
        assertThat(get("/users/9007199254740992", user.token()).statusCode()).isEqualTo(400);
        assertThat(put("/cart/items/0", Map.of("quantity", 1), user.token()).statusCode()).isEqualTo(400);
        assertThat(get("/orders/0", user.token()).statusCode()).isEqualTo(400);
        assertThat(get("/orders/9007199254740992", user.token()).statusCode()).isEqualTo(400);

        // Граница длины q: 120 ок, 121 -> 400
        assertThat(get("/products?q=" + "a".repeat(120), user.token()).statusCode()).isEqualTo(200);
        assertThat(get("/products?q=" + "a".repeat(121), user.token()).statusCode()).isEqualTo(400);

        // Неизвестные и дублирующиеся query -> 400
        assertThat(get("/products?limit=10", user.token()).statusCode()).isEqualTo(400);
        assertThat(get("/products?q=a&q=b", user.token()).statusCode()).isEqualTo(400);
        assertThat(get("/cart?userId=1", user.token()).statusCode()).isEqualTo(400);

        // Буквальный поиск по %, _, ' без раскрытия draft и поля published, с порядком по id
        JsonNode percentResults = json(get("/products?q=" + encode("%"), user.token()));
        assertThat(percentResults.size()).isOne();
        assertThat(percentResults.get(0).get("id").asLong()).isEqualTo(percentId);
        assertThat(percentResults.get(0).has("published")).isFalse();

        JsonNode underscoreResults = json(get("/products?q=" + encode("_"), user.token()));
        assertThat(underscoreResults.size()).isOne();
        assertThat(underscoreResults.get(0).get("id").asLong()).isEqualTo(underscoreId);

        JsonNode apostropheResults = json(get("/products?q=" + encode("O'Reilly"), user.token()));
        assertThat(apostropheResults.size()).isOne();
        assertThat(apostropheResults.get(0).get("id").asLong()).isEqualTo(apostropheId);

        JsonNode allProducts = json(get("/products", user.token()));
        List<Long> allIds = new ArrayList<>();
        allProducts.forEach(node -> {
            allIds.add(node.get("id").asLong());
            assertThat(node.has("published")).isFalse();
        });
        assertThat(allIds).isSorted().doesNotContain(draftId);
    }

    @Test
    @DisplayName("BL-02 (protected): 100 различных товаров допускается, 101-й даёт 400, обновление существующего 200")
    void protectedCartDistinctItemsLimit100() throws Exception {
        Account user = registerAndLogin();
        List<Long> productIds = new ArrayList<>(101);
        productIds.add(lampId);
        for (int i = 2; i <= 101; i++) {
            productIds.add(insertProduct("Item " + i, "Bulk item", 100, true));
        }

        for (int i = 0; i < 100; i++) {
            HttpResponse<String> added = put("/cart/items/" + productIds.get(i), Map.of("quantity", 1), user.token());
            assertThat(added.statusCode()).isEqualTo(200);
        }

        HttpResponse<String> overLimit = put("/cart/items/" + productIds.get(100), Map.of("quantity", 1), user.token());
        assertThat(overLimit.statusCode()).isEqualTo(400);

        HttpResponse<String> updateExisting = put("/cart/items/" + productIds.getFirst(), Map.of("quantity", 2), user.token());
        assertThat(updateExisting.statusCode()).isEqualTo(200);
        assertThat(json(updateExisting).get("items").size()).isEqualTo(100);
    }

    @Test
    @DisplayName("Protected: целочисленное округление скидки вниз (floor) и 100% купон с total = 0")
    void protectedFloorDiscountAnd100PercentCoupon() throws Exception {
        long oddPriceProductId = insertProduct("Odd Lamp", "Price 999", 999, true);
        insertCoupon("TEN10", 10, Instant.now().plusSeconds(3600), 5, 0);
        insertCoupon("FREE100", 100, Instant.now().plusSeconds(3600), 5, 0);

        Account user = registerAndLogin();
        assertThat(put("/cart/items/" + oddPriceProductId, Map.of("quantity", 1), user.token()).statusCode()).isEqualTo(200);
        assertThat(put("/cart/coupon", Map.of("code", "TEN10"), user.token()).statusCode()).isEqualTo(200);

        HttpResponse<String> flooredOrder = checkout(user.token(), newKey(), 2L, 900L);
        assertThat(flooredOrder.statusCode()).isEqualTo(201);
        JsonNode flooredBody = json(flooredOrder);
        assertThat(flooredBody.get("subtotal").asLong()).isEqualTo(999L);
        assertThat(flooredBody.get("discount").asLong()).isEqualTo(99L);
        assertThat(flooredBody.get("total").asLong()).isEqualTo(900L);

        // Новая покупка после очистки корзины с 100% купоном
        assertThat(put("/cart/items/" + oddPriceProductId, Map.of("quantity", 1), user.token()).statusCode()).isEqualTo(200);
        assertThat(put("/cart/coupon", Map.of("code", "FREE100"), user.token()).statusCode()).isEqualTo(200);

        HttpResponse<String> freeOrder = checkout(user.token(), newKey(), 5L, 0L);
        assertThat(freeOrder.statusCode()).isEqualTo(201);
        JsonNode freeBody = json(freeOrder);
        assertThat(freeBody.get("subtotal").asLong()).isEqualTo(999L);
        assertThat(freeBody.get("discount").asLong()).isEqualTo(999L);
        assertThat(freeBody.get("total").asLong()).isZero();
    }

    @Test
    @DisplayName("RP-01/RP-02 (protected): порядок JSON-полей, повтор после изменения корзины, некэширование 409, изоляция key по user, устаревшая revision и пустая корзина")
    void protectedIdempotencyAndReplayEdgeCases() throws Exception {
        Account userA = registerAndLogin();
        Account userB = registerAndLogin();

        // Пустая корзина -> 409
        assertThat(checkout(userA.token(), newKey(), 0L, 0L).statusCode()).isEqualTo(409);

        // Ошибка 409 не кэшируется: повтор того же Idempotency-Key с верным quotedTotal даёт 201
        assertThat(put("/cart/items/" + lampId, Map.of("quantity", 1), userA.token()).statusCode()).isEqualTo(200);
        String keyA = newKey();
        assertThat(checkout(userA.token(), keyA, 1L, 1L).statusCode()).isEqualTo(409);

        HttpResponse<String> created = postRawJson(
                "/orders", "{\"cartRevision\":1,\"quotedTotal\":1500}", keyA, userA.token(), null);
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("Idempotency-Replayed")).contains("false");
        long orderIdA = json(created).get("id").asLong();

        // Повтор с другим порядком JSON-полей -> прежний 201 и Idempotency-Replayed: true
        HttpResponse<String> reorderedReplay = postRawJson(
                "/orders", "{\"quotedTotal\":1500,\"cartRevision\":1}", keyA, userA.token(), null);
        assertThat(reorderedReplay.statusCode()).isEqualTo(201);
        assertThat(reorderedReplay.headers().firstValue("Idempotency-Replayed")).contains("true");
        assertThat(json(reorderedReplay).get("id").asLong()).isEqualTo(orderIdA);

        // Добавляем товар в новую корзину (revision стал 3), повторяем старый keyA -> прежний Order, корзина не очищена
        assertThat(put("/cart/items/" + lampId, Map.of("quantity", 2), userA.token()).statusCode()).isEqualTo(200);
        HttpResponse<String> replayAfterCartChange = checkout(userA.token(), keyA, 1L, 1500L);
        assertThat(replayAfterCartChange.statusCode()).isEqualTo(201);
        assertThat(replayAfterCartChange.headers().firstValue("Idempotency-Replayed")).contains("true");
        assertThat(json(replayAfterCartChange).get("id").asLong()).isEqualTo(orderIdA);
        JsonNode currentCart = json(get("/cart", userA.token()));
        assertThat(currentCart.get("revision").asLong()).isEqualTo(3L);
        assertThat(currentCart.get("items").size()).isOne();

        // Устаревшая неоформленная revision (2) -> 409, актуальная новая revision (3) с новым ключом -> 201
        assertThat(checkout(userA.token(), newKey(), 2L, 3000L).statusCode()).isEqualTo(409);
        HttpResponse<String> secondOrder = checkout(userA.token(), newKey(), 3L, 3000L);
        assertThat(secondOrder.statusCode()).isEqualTo(201);
        assertThat(secondOrder.headers().firstValue("Idempotency-Replayed")).contains("false");
        assertThat(ordersCountForUser(userA.id())).isEqualTo(2);

        // Изоляция Idempotency-Key между пользователями: userB с тем же keyA создаёт свой заказ
        assertThat(put("/cart/items/" + lampId, Map.of("quantity", 1), userB.token()).statusCode()).isEqualTo(200);
        HttpResponse<String> userBOrder = checkout(userB.token(), keyA, 1L, 1500L);
        assertThat(userBOrder.statusCode()).isEqualTo(201);
        assertThat(userBOrder.headers().firstValue("Idempotency-Replayed")).contains("false");
        assertThat(json(userBOrder).get("id").asLong()).isNotEqualTo(orderIdA);
        assertThat(ordersCountForUser(userB.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("SQL-оракул check_business_invariants возвращает 0 нарушений после benign-операций и атак в protected")
    void businessInvariantsOracleHoldsAfterProtectedOperationsAndAttacks() throws Exception {
        Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        insertCoupon("VALID10", 10, base.plusSeconds(3600), 5, 0);
        insertCoupon("FREE100", 100, base.plusSeconds(3600), 2, 0);
        insertCoupon("RACE1", 15, base.plusSeconds(3600), 1, 0);
        insertCoupon("EXPIRED20", 20, base.minusSeconds(60), 5, 0);
        insertCoupon("EXHAUSTED20", 20, base.plusSeconds(3600), 1, 1);

        String baselineJson = snapshotBaselineJson();

        // 1. Benign-покупки и replay того же ключа / конфликт другого тела
        Account buyer = registerAndLogin();
        assertThat(put("/cart/items/" + lampId, Map.of("quantity", 2), buyer.token()).statusCode()).isEqualTo(200);
        assertThat(put("/cart/coupon", Map.of("code", "VALID10"), buyer.token()).statusCode()).isEqualTo(200);
        String key1 = newKey();
        assertThat(checkout(buyer.token(), key1, 2L, 2700L).statusCode()).isEqualTo(201);
        assertThat(checkout(buyer.token(), key1, 2L, 2700L).statusCode()).isEqualTo(201);
        assertThat(checkout(buyer.token(), key1, 2L, 2600L).statusCode()).isEqualTo(409);

        // 2. Попытки BL-01 / BL-02 / BL-04
        Account attacker = registerAndLogin();
        assertThat(put("/cart/items/" + lampId, Map.of("quantity", 0), attacker.token()).statusCode()).isEqualTo(400);
        assertThat(put("/cart/items/" + lampId, Map.of("quantity", 1), attacker.token()).statusCode()).isEqualTo(200);
        assertThat(checkout(attacker.token(), newKey(), 1L, 1L).statusCode()).isEqualTo(409);
        assertThat(put("/cart/coupon", Map.of("code", "EXPIRED20"), attacker.token()).statusCode()).isEqualTo(200);
        assertThat(checkout(attacker.token(), newKey(), 2L, 1200L).statusCode()).isEqualTo(409);
        assertThat(put("/cart/coupon", Map.of("code", "EXHAUSTED20"), attacker.token()).statusCode()).isEqualTo(200);
        assertThat(checkout(attacker.token(), newKey(), 3L, 1200L).statusCode()).isEqualTo(409);
        assertThat(put("/cart/coupon", Map.of("code", "FREE100"), attacker.token()).statusCode()).isEqualTo(200);
        assertThat(checkout(attacker.token(), newKey(), 4L, 0L).statusCode()).isEqualTo(201);

        // 3. Гонка 4 пользователей за купон RACE1 (max_uses = 1)
        List<Account> racers = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            Account racer = registerAndLogin();
            assertThat(put("/cart/items/" + lampId, Map.of("quantity", 1), racer.token()).statusCode()).isEqualTo(200);
            assertThat(put("/cart/coupon", Map.of("code", "RACE1"), racer.token()).statusCode()).isEqualTo(200);
            racers.add(racer);
        }
        List<HttpResponse<String>> raceResponses = runConcurrently(4,
                index -> checkout(racers.get(index).token(), newKey(), 2L, 1275L));
        assertThat(raceResponses.stream().filter(r -> r.statusCode() == 201).count()).isEqualTo(1);
        assertThat(raceResponses.stream().filter(r -> r.statusCode() == 409).count()).isEqualTo(3);

        // 4. Независимый SQL-оракул check_business_invariants должен вернуть 0 нарушений
        List<String> violations = adminJdbc.sql("""
                        SELECT invariant_id || ':' || entity || ':' || entity_id || ':' || details::text
                        FROM check_business_invariants(CAST(:baseline AS jsonb))
                        """)
                .param("baseline", baselineJson)
                .query(String.class)
                .list();
        assertThat(violations).isEmpty();
    }

    @Test
    @DisplayName("Protected (rollback): сбой при вставке заказа или очистке корзины откатывает списание купона и заказ")
    void checkoutRollsBackCouponAndOrderOnCriticalStepFailure() throws Exception {
        long couponId = insertCoupon("ROLLBACK10", 10, Instant.now().plusSeconds(3600), 1, 0);
        String baselineJson = snapshotBaselineJson();

        Account user = registerAndLogin();
        assertThat(put("/cart/items/" + lampId, Map.of("quantity", 2), user.token()).statusCode()).isEqualTo(200);
        assertThat(put("/cart/coupon", Map.of("code", "ROLLBACK10"), user.token()).statusCode()).isEqualTo(200);
        String key = newKey();

        // 1. Сбой при сохранении заказа после tryConsume купона -> полный откат в PostgreSQL
        doThrow(new DataAccessResourceFailureException("Сбой сохранения заказа"))
                .when(orderRepository).insert(any(NewOrder.class));
        HttpResponse<String> insertFailed = checkout(user.token(), key, 2L, 2700L);
        assertThat(insertFailed.statusCode()).isEqualTo(500);
        assertCheckoutRolledBack(user, couponId);

        // 2. Сбой при очистке корзины после tryConsume купона и вставки заказа -> полный откат всех шагов
        reset(orderRepository);
        doThrow(new DataAccessResourceFailureException("Сбой очистки корзины"))
                .when(cartRepository).clear(anyLong(), any(Instant.class));
        HttpResponse<String> clearFailed = checkout(user.token(), key, 2L, 2700L);
        assertThat(clearFailed.statusCode()).isEqualTo(500);
        assertCheckoutRolledBack(user, couponId);

        // 3. После восстановления повтор с тем же Idempotency-Key успешно оформляет ровно один заказ
        reset(orderRepository, cartRepository);
        HttpResponse<String> recovered = checkout(user.token(), key, 2L, 2700L);
        assertThat(recovered.statusCode()).isEqualTo(201);
        assertThat(recovered.headers().firstValue("Idempotency-Replayed")).contains("false");
        assertThat(couponUsedCount(couponId)).isEqualTo(1L);
        assertThat(ordersCountForUser(user.id())).isEqualTo(1);

        List<String> violations = adminJdbc.sql("""
                        SELECT invariant_id || ':' || entity || ':' || entity_id || ':' || details::text
                        FROM check_business_invariants(CAST(:baseline AS jsonb))
                        """)
                .param("baseline", baselineJson)
                .query(String.class)
                .list();
        assertThat(violations).isEmpty();
    }

    private void assertCheckoutRolledBack(Account user, long couponId) throws Exception {
        assertThat(couponUsedCount(couponId)).isZero();
        assertThat(ordersCountForUser(user.id())).isZero();
        Integer orderItemsCount = jdbc.sql("SELECT count(*) FROM order_items")
                .query(Integer.class)
                .single();
        assertThat(orderItemsCount).isZero();

        JsonNode cart = json(get("/cart", user.token()));
        assertThat(cart.get("revision").asLong()).isEqualTo(2L);
        assertThat(cart.get("items").size()).isOne();
        assertThat(cart.get("coupon").get("code").asString()).isEqualTo("ROLLBACK10");
    }

    private String snapshotBaselineJson() {
        List<Map<String, Object>> catalog = jdbc.sql(
                        "SELECT id, name, description, price, published FROM products ORDER BY id")
                .query((rs, _) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("product_id", rs.getLong("id"));
                    row.put("name", rs.getString("name"));
                    row.put("description", rs.getString("description"));
                    row.put("price", rs.getLong("price"));
                    row.put("published", rs.getBoolean("published"));
                    return row;
                })
                .list();

        List<Map<String, Object>> coupons = jdbc.sql(
                        "SELECT id, code, discount_percent, expires_at, max_uses FROM coupons ORDER BY id")
                .query((rs, _) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("coupon_id", rs.getLong("id"));
                    row.put("code", rs.getString("code"));
                    row.put("discount_percent", rs.getInt("discount_percent"));
                    row.put("expires_at", rs.getObject("expires_at", OffsetDateTime.class).toInstant().toString());
                    row.put("max_uses", rs.getLong("max_uses"));
                    return row;
                })
                .list();

        List<Map<String, Object>> couponCounters = jdbc.sql(
                        "SELECT id, used_count FROM coupons ORDER BY id")
                .query((rs, _) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("coupon_id", rs.getLong("id"));
                    row.put("used_count", rs.getLong("used_count"));
                    return row;
                })
                .list();

        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("catalog", catalog);
        baseline.put("coupons", coupons);
        baseline.put("couponCounters", couponCounters);
        baseline.put("orderIds", List.of());
        return jsonMapper.writeValueAsString(baseline);
    }
}
