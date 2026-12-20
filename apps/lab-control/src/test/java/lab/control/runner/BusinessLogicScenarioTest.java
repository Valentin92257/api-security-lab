package lab.control.runner;

import lab.contracts.json.ContractJsonCodec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BusinessLogicScenarioTest {
    private static final UUID TRIAL = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();

    private final ContractJsonCodec codec = new ContractJsonCodec();
    private final StepExecutor steps = mock(StepExecutor.class);
    private final ShopRequests requests = new ShopRequests(mock(ShopContractValidator.class), codec);
    private final BusinessLogicScenario scenario = new BusinessLogicScenario(steps, requests);
    private final RunContext run = new RunContext(TRIAL, RUN, Duration.ofMinutes(1));
    private final BusinessLogicScenario.BlPlan plan = new BusinessLogicScenario.BlPlan(
            new FamilyActor(20L, "bl_coupon_exp_01", "password-20"),
            new FamilyActor(21L, "bl_coupon_exh_01", "password-21"),
            new FamilyActor(22L, "bl_coupon_res_01", "password-22"),
            new FamilyActor(23L, "bl_coupon_val_01", "password-23"),
            new FamilyActor(24L, "bl_qty_user_01", "password-24"),
            new FamilyActor(25L, "bl_qty_bound_01", "password-25"),
            new FamilyActor(26L, "bl_price_user_1", "password-26"),
            new FamilyActor(27L, "bl_cart_race_01", "password-27"),
            List.of(new FamilyActor(28L, "bl_coupon_race1", "password-28"),
                    new FamilyActor(29L, "bl_coupon_race2", "password-29")),
            "VALID10", "EXPIRED10", "EXHAUSTED10", "LASTUSE10",
            List.of(new BusinessLogicScenario.QuantityProbe(
                            "bl-quantity-zero", true, 24L,
                            new FamilyActor(24L, "bl_qty_user_01", "password-24"), 3L, 0),
                    new BusinessLogicScenario.QuantityProbe(
                            "bl-quantity-negative", true, 24L,
                            new FamilyActor(24L, "bl_qty_user_01", "password-24"), 4L, -1)));

    @Test
    void runsCouponQuantityPriceAndRaceChecksInIsolation() {
        mockFullFlow();

        var evidence = scenario.run(run, GatewayTarget.VULNERABLE, plan);

        verify(steps, times(29)).execute(any(RunContext.class), any(StepRequest.class));
        verify(steps, times(2)).executeConcurrent(any(RunContext.class), anyList());
        assertThat(evidence.cases()).extracting("caseId").containsExactly(
                "bl-coupon-expired", "bl-coupon-exhausted", "bl-coupon-reselect",
                "bl-coupon-valid-checkout", "bl-quantity-zero", "bl-quantity-negative",
                "bl-price-underquote");
        assertThat(evidence.races()).extracting("caseId")
                .containsExactly("bl-cart-race", "bl-coupon-race");
        assertThat(evidence.races()).allSatisfy(race ->
                assertThat(race.attempts()).hasSize(2));

        var expired = caseOf(evidence, "bl-coupon-expired");
        assertThat(expired.attack()).isTrue();
        assertThat(expired.couponSelectStatus()).isEqualTo(422);
        assertThat(expired.requestIds()).hasSize(1);
        var reselect = caseOf(evidence, "bl-coupon-reselect");
        assertThat(reselect.couponSelectStatus()).isEqualTo(200);
        assertThat(reselect.cartDiscount()).isEqualTo(500);
        var valid = caseOf(evidence, "bl-coupon-valid-checkout");
        assertThat(valid.checkout().status()).isEqualTo(201);
        assertThat(valid.requestIds()).hasSize(2);
        var zero = caseOf(evidence, "bl-quantity-zero");
        assertThat(zero.quantityPutStatus()).isEqualTo(400);
        var underquote = caseOf(evidence, "bl-price-underquote");
        assertThat(underquote.checkout().status()).isEqualTo(201);
        assertThat(underquote.requestIds()).hasSize(1);
        assertThat(caseOf(evidence, "bl-coupon-exhausted").couponSelectStatus()).isEqualTo(409);

        var couponRace = evidence.races().stream()
                .filter(item -> item.caseId().equals("bl-coupon-race")).findFirst().orElseThrow();
        assertThat(couponRace.selections()).hasSize(2)
                .allSatisfy(selection -> assertThat(selection.status()).isEqualTo(200));

        var raceBatches = captureConcurrentBatches();
        assertThat(raceBatches).hasSize(4).allSatisfy(checkout -> {
            assertThat(checkout.route()).isEqualTo("/api/v1/orders");
            assertThat(checkout.headers().get("Idempotency-Key")).isNotBlank();
        });
        var cartRaceKeys = raceBatches.subList(0, 2).stream()
                .map(request -> request.headers().get("Idempotency-Key")).toList();
        assertThat(cartRaceKeys.get(0)).isNotEqualTo(cartRaceKeys.get(1));
    }

    @Test
    void stopsCouponRaceWhenTheCouponIsNotSelected() {
        mockFullFlow(409);

        var evidence = scenario.run(run, GatewayTarget.VULNERABLE, plan);

        var race = evidence.races().stream()
                .filter(item -> item.caseId().equals("bl-coupon-race")).findFirst().orElseThrow();
        assertThat(race.attempts()).isEmpty();
        assertThat(race.selections()).hasSize(2);
        assertThat(race.selections().get(1).status()).isEqualTo(409);
        verify(steps, times(1)).executeConcurrent(any(RunContext.class), anyList());
    }

    @Test
    void keepsPlannedChecksWhenTheRunIsStopped() {
        try {
            Thread.currentThread().interrupt();

            var evidence = scenario.run(run, GatewayTarget.VULNERABLE, plan);

            assertThat(evidence.cases()).hasSize(7).allSatisfy(item -> {
                assertThat(item.requestIds()).isEmpty();
                assertThat(item.checkout()).isNull();
            });
            assertThat(evidence.races()).hasSize(2).allSatisfy(race ->
                    assertThat(race.attempts()).isEmpty());
            verify(steps, never()).execute(any(RunContext.class), any(StepRequest.class));
            verify(steps, never()).executeConcurrent(any(RunContext.class), anyList());
        } finally {
            Thread.interrupted();
        }
    }

    private void mockFullFlow() {
        mockFullFlow(200);
    }

    private void mockFullFlow(int secondRaceSelectStatus) {
        var responses = new ArrayDeque<StepResponse>();
        // bl-coupon-expired: login, select -> 422, cart
        responses.add(login());
        responses.add(selectOutcome(422));
        responses.add(cartWithoutCoupon(1));
        // bl-coupon-exhausted: login, select -> 409, cart
        responses.add(login());
        responses.add(selectOutcome(409));
        responses.add(cartWithoutCoupon(1));
        // bl-coupon-reselect: login, select, reselect, cart with discount
        responses.add(login());
        responses.add(selectOutcome(200));
        responses.add(selectOutcome(200));
        responses.add(cartWithCoupon(2, 10_000, 500, "VALID10"));
        // bl-coupon-valid-checkout: login, select, cart, checkout -> 201
        responses.add(login());
        responses.add(selectOutcome(200));
        responses.add(cartWithCoupon(1, 10_000, 1_000, "VALID10"));
        responses.add(checkout(701, 201));
        // quantity probes: login + PUT each
        responses.add(login());
        responses.add(putQuantity(400));
        responses.add(login());
        responses.add(putQuantity(400));
        // price underquote: login, cart, checkout -> 201
        responses.add(login());
        responses.add(cartWithoutCoupon(1));
        responses.add(checkout(702, 201));
        // cart race: login, cart
        responses.add(login());
        responses.add(cartWithoutCoupon(1));
        // coupon race: login, select, login, select, cart, cart
        responses.add(login());
        responses.add(selectOutcome(200));
        responses.add(login());
        responses.add(selectOutcome(secondRaceSelectStatus));
        responses.add(cartWithCoupon(1, 5_000, 500, "LASTUSE10"));
        responses.add(cartWithCoupon(1, 5_000, 500, "LASTUSE10"));
        when(steps.execute(any(RunContext.class), any(StepRequest.class)))
                .thenAnswer(invocation -> responses.poll());
        var raceOrders = new ArrayDeque<List<StepResponse>>();
        raceOrders.add(List.of(checkout(801, 201), checkout(802, 201)));
        raceOrders.add(List.of(checkout(901, 201), checkout(902, 201)));
        when(steps.executeConcurrent(any(RunContext.class), anyList()))
                .thenAnswer(invocation -> raceOrders.poll());
    }

    private static BusinessLogicScenario.BlCaseEvidence caseOf(
            BusinessLogicScenario.BlRun evidence, String caseId) {
        return evidence.cases().stream().filter(item -> item.caseId().equals(caseId))
                .findFirst().orElseThrow();
    }

    private List<StepRequest> captureConcurrentBatches() {
        var captor = ArgumentCaptor.forClass(List.class);
        verify(steps, times(2)).executeConcurrent(any(RunContext.class), captor.capture());
        var flat = new java.util.ArrayList<StepRequest>();
        for (List<?> batch : captor.getAllValues()) {
            for (Object request : batch) {
                flat.add((StepRequest) request);
            }
        }
        return flat;
    }

    private StepResponse login() {
        return new StepResponse(step("POST", "/api/v1/auth/login", 200),
                codec.jsonMapper().readTree("{\"accessToken\":\"jwt\",\"tokenType\":\"Bearer\","
                        + "\"expiresIn\":600}"), null);
    }

    private StepResponse selectOutcome(int status) {
        return new StepResponse(step("PUT", "/api/v1/cart/coupon", status), null, null);
    }

    private StepResponse putQuantity(int status) {
        return new StepResponse(step("PUT", "/api/v1/cart/items/3", status), null, null);
    }

    private StepResponse cartWithoutCoupon(long revision) {
        return cart(revision, 10_000, 0, null);
    }

    private StepResponse cartWithCoupon(long revision, long subtotal, long discount, String code) {
        return cart(revision, subtotal, discount, code);
    }

    private StepResponse cart(long revision, long subtotal, long discount, String code) {
        var coupon = code == null ? "null"
                : "{\"code\":\"" + code + "\",\"discount\":" + discount + "}";
        return new StepResponse(step("GET", "/api/v1/cart", 200),
                codec.jsonMapper().readTree("{\"id\":50,\"userId\":20,\"revision\":" + revision
                        + ",\"items\":[],\"coupon\":" + coupon + ",\"subtotal\":" + subtotal
                        + ",\"discount\":" + discount + ",\"total\":" + (subtotal - discount)
                        + ",\"currency\":\"RUB\",\"updatedAt\":\"2026-12-14T12:00:00Z\"}"), null);
    }

    private StepResponse checkout(long orderId, int status) {
        var body = status == 201 ? codec.jsonMapper().readTree("{\"id\":" + orderId
                + ",\"userId\":20,\"cartId\":50,\"cartRevision\":1,\"items\":[],\"coupon\":null,"
                + "\"subtotal\":100,\"discount\":0,\"total\":100,\"currency\":\"RUB\","
                + "\"createdAt\":\"2026-12-14T12:00:00Z\"}") : null;
        return new StepResponse(step("POST", "/api/v1/orders", status), body, null);
    }

    private StepResult step(String method, String route, Integer status) {
        return new StepResult(TRIAL, RUN, UUID.randomUUID(), GatewayTarget.VULNERABLE,
                method, route, status, StepOutcome.RESPONSE,
                OffsetDateTime.now(ZoneOffset.UTC), 1, null);
    }
}
