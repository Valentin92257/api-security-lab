package lab.shop.secured;

import lab.contracts.shop.model.*;
import lab.shop.PostgreSQLIntegrationTest;
import lab.shop.api.exception.BadRequestException;
import lab.shop.api.exception.ConflictException;
import lab.shop.api.exception.NotFoundException;
import lab.shop.application.BusinessClock;
import lab.shop.application.model.CheckoutResult;
import lab.shop.application.repository.CartRepository;
import lab.shop.application.repository.UserRepository;
import lab.shop.application.service.CartService;
import lab.shop.application.service.OrderService;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Tuple;
import net.jqwik.api.sessions.JqwikSession;
import net.jqwik.api.state.Action;
import net.jqwik.api.state.ActionChain;
import net.jqwik.api.state.ActionChainArbitrary;
import net.jqwik.api.state.Transformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles("protected")
@Import(ProtectedCheckoutStateModelIntegrationTest.FixedClockConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("Property-based проверка state model корзины и checkout в protected (jqwik)")
class ProtectedCheckoutStateModelIntegrationTest extends PostgreSQLIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final String SEED = "20260101";
    private static final int CHAIN_COUNT = 25;
    private static final int MAX_STEPS = 14;

    private long sequence;

    @Autowired
    private CartService cartService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CartRepository cartRepository;

    @Autowired
    private BusinessClock businessClock;

    @Autowired
    private JsonMapper jsonMapper;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        businessClock.reset();
        cleanDatabase();
    }

    @Test
    @DisplayName("Случайные цепочки setQuantity/selectCoupon/checkout/retry совпадают с независимой моделью")
    void randomActionChainsMatchIndependentStateModel() {
        sequence = 0L;
        JqwikSession.run(SEED, () -> {
            ActionChainArbitrary<ExpectedModel> chains = ActionChain.startWith(this::createFreshModel)
                    .withAction(5, setQuantityAction())
                    .withAction(3, selectCouponAction())
                    .withAction(5, checkoutAction())
                    .withAction(4, retryAction())
                    .withAction(1, advanceClockAction())
                    .withMaxTransformations(MAX_STEPS);

            List<ActionChain<ExpectedModel>> sampled = chains.sampleStream().limit(CHAIN_COUNT).toList();
            for (int i = 0; i < sampled.size(); ++i) {
                ExpectedModel finalModel = sampled.get(i)
                        .withInvariant("Согласованность состояния с моделью", this::assertStateMatchesModel)
                        .run();
                assertDatabaseInvariantsHold(finalModel, i);
                JqwikSession.finishTry();
            }
        });
    }

    @Test
    @DisplayName("Повтор ключа после очистки/правки корзины и границы истечения купона (now == expires_at) + изоляция пользователей")
    void replayAfterCartMutationCouponExpiryAndUserIsolation() {
        sequence = 0L;
        JqwikSession.run(SEED + "1", () -> {
            List<List<Integer>> samples = Arbitraries.integers().between(1, 99).list().ofSize(3)
                    .sampleStream().limit(10).toList();

            for (int i = 0; i < samples.size(); ++i) {
                ExpectedModel model = createFreshModel();
                List<Integer> quantities = samples.get(i);
                for (int p = 0; p < model.published.size(); ++p) {
                    applyQuantity(model, model.published.get(p).id(), quantities.get(p));
                }
                applyCoupon(model, "  short10 ");

                String key = newKey();
                long rev = model.revision;
                long total = model.expectedTotal();
                Order created = applyValidCheckout(model, key);

                // Правка очищенной корзины и сдвиг часов ровно на границу expires_at (now == T0 + 10m -> EXPIRED)
                ProductSpec firstProduct = model.published.getFirst();
                applyQuantity(model, firstProduct.id(), quantities.getFirst() == 1 ? 2 : 1);
                advanceTime(model, Duration.ofMinutes(10));

                // Реальная проверка границы now == expires_at через CartService и OrderService
                applyCoupon(model, "SHORT10");
                assertThat(cartService.getCart().getCoupon().getEligibility()).isEqualTo(CartCoupon.EligibilityEnum.EXPIRED);
                assertThatThrownBy(() -> orderService.checkout(
                        newKey(), new CheckoutRequest(model.revision, model.expectedTotal())))
                        .isInstanceOf(ConflictException.class);

                // Повтор прежнего ключа и тела после очистки/правки корзины и истечения купона -> replayed=true, исходный заказ
                CheckoutResult replayed = orderService.checkout(key, new CheckoutRequest(rev, total));
                assertThat(replayed.replayed()).isTrue();
                assertThat(replayed.order()).isEqualTo(created);

                // Изменённый body или новый ключ на оформленную ревизию -> 409
                assertThatThrownBy(() -> orderService.checkout(key, new CheckoutRequest(rev, total + 1)))
                        .isInstanceOf(ConflictException.class);
                assertThatThrownBy(() -> orderService.checkout(newKey(), new CheckoutRequest(rev, total)))
                        .isInstanceOf(ConflictException.class);

                // Второй пользователь: чужой заказ недоступен (404), чужой key не отдаёт replay и свободно оформляет свой заказ
                authenticate(model.otherUserId);
                assertThatThrownBy(() -> orderService.getOrder(created.getId())).isInstanceOf(NotFoundException.class);
                assertThatThrownBy(() -> orderService.checkout(key, new CheckoutRequest(rev, total)))
                        .isInstanceOf(ConflictException.class);
                cartService.setCartQuantity(firstProduct.id(), new SetQuantityRequest(1));
                CheckoutResult otherOrder = orderService.checkout(key, new CheckoutRequest(1L, firstProduct.price()));
                assertThat(otherOrder.replayed()).isFalse();
                assertThat(otherOrder.order().getUserId()).isEqualTo(model.otherUserId);
                assertThat(otherOrder.order().getId()).isNotEqualTo(created.getId());

                authenticate(model.userId);
                assertStateMatchesModel(model);
                assertDatabaseInvariantsHold(model, i);
                JqwikSession.finishTry();
            }
        });
    }

    private Action.Dependent<ExpectedModel> setQuantityAction() {
        return state -> Arbitraries.frequencyOf(
                Tuple.of(7, Combinators.combine(
                        Arbitraries.of(state.published),
                        Arbitraries.frequencyOf(
                                Tuple.of(5, Arbitraries.integers().between(1, 99)),
                                Tuple.of(2, Arbitraries.of(1, 99)),
                                Tuple.of(3, state.items.isEmpty()
                                        ? Arbitraries.of(1)
                                        : Arbitraries.of(new ArrayList<>(state.items.values()))))
                ).as((product, qty) -> Transformer.mutate(
                        "setQty(%d,%d)".formatted(product.id(), qty),
                        model -> applyQuantity(model, product.id(), qty)))),
                Tuple.of(2, Arbitraries.of(-1, 0, 100).map(qty -> Transformer.mutate(
                        "setBadQty(%d)".formatted(qty),
                        model -> {
                            model.previousRevision = model.revision;
                            assertThatThrownBy(() -> cartService.setCartQuantity(
                                    model.published.getFirst().id(), new SetQuantityRequest(qty)))
                                    .isInstanceOf(BadRequestException.class);
                        }))),
                Tuple.of(1, Arbitraries.of(state.draft.id(), state.draft.id() + 10_000L).map(id -> Transformer.mutate(
                        "setUnavailableProduct(%d)".formatted(id),
                        model -> {
                            model.previousRevision = model.revision;
                            assertThatThrownBy(() -> cartService.setCartQuantity(id, new SetQuantityRequest(1)))
                                    .isInstanceOf(NotFoundException.class);
                        }))));
    }

    private Action.Dependent<ExpectedModel> selectCouponAction() {
        return state -> {
            List<String> validInputs = new ArrayList<>();
            for (CouponSpec coupon : state.coupons.values()) {
                validInputs.add(coupon.code());
                validInputs.add(" " + coupon.code().toLowerCase(Locale.ROOT) + " ");
            }
            return Arbitraries.frequencyOf(
                    Tuple.of(7, Arbitraries.of(validInputs).map(raw -> Transformer.mutate(
                            "selectCoupon(%s)".formatted(raw),
                            model -> applyCoupon(model, raw)))),
                    Tuple.of(2, Arbitraries.of("UNKNOWN99", "NO_COUPON").map(code -> Transformer.mutate(
                            "selectMissingCoupon(%s)".formatted(code),
                            model -> {
                                model.previousRevision = model.revision;
                                assertThatThrownBy(() -> cartService.selectCoupon(new SelectCouponRequest(code)))
                                        .isInstanceOf(NotFoundException.class);
                            }))),
                    Tuple.of(1, Arbitraries.of("   ", "bad code!").map(code -> Transformer.mutate(
                            "selectInvalidCoupon(%s)".formatted(code),
                            model -> {
                                model.previousRevision = model.revision;
                                assertThatThrownBy(() -> cartService.selectCoupon(new SelectCouponRequest(code)))
                                        .isInstanceOf(BadRequestException.class);
                            }))));
        };
    }

    private Action.Dependent<ExpectedModel> checkoutAction() {
        return state -> {
            List<Long> badRevs = new ArrayList<>();
            if (state.revision > 0) {
                badRevs.add(state.revision - 1);
            }
            badRevs.add(state.revision + 1);
            badRevs.addAll(state.checkedOutRevisions);

            return Arbitraries.frequencyOf(
                    Tuple.of(5, Arbitraries.just(Transformer.mutate(
                            "checkout(rev=%d)".formatted(state.revision),
                            model -> {
                                String key = newKey();
                                if (!model.canCheckoutNow()) {
                                    model.previousRevision = model.revision;
                                    assertThatThrownBy(() -> orderService.checkout(
                                            key, new CheckoutRequest(model.revision, model.expectedTotal())))
                                            .isInstanceOf(ConflictException.class);
                                    return;
                                }
                                applyValidCheckout(model, key);
                            }))),
                    Tuple.of(2, Arbitraries.of(badRevs).map(staleRev -> Transformer.mutate(
                            "checkoutStaleRev(%d)".formatted(staleRev),
                            model -> {
                                model.previousRevision = model.revision;
                                assertThatThrownBy(() -> orderService.checkout(
                                        newKey(), new CheckoutRequest(staleRev, model.expectedTotal())))
                                        .isInstanceOf(ConflictException.class);
                            }))),
                    Tuple.of(2, Arbitraries.of(-1L, 1L, 50L).map(delta -> Transformer.mutate(
                            "checkoutWrongTotal(%+d)".formatted(delta),
                            model -> {
                                long actual = model.expectedTotal();
                                long wrong = actual + delta >= 0 && actual + delta != actual ? actual + delta : actual + 1;
                                model.previousRevision = model.revision;
                                assertThatThrownBy(() -> orderService.checkout(
                                        newKey(), new CheckoutRequest(model.revision, wrong)))
                                        .isInstanceOf(ConflictException.class);
                            }))),
                    Tuple.of(1, Arbitraries.of("short", "bad key with spaces!").map(badKey -> Transformer.mutate(
                            "checkoutBadKey(%s)".formatted(badKey),
                            model -> {
                                model.previousRevision = model.revision;
                                assertThatThrownBy(() -> orderService.checkout(
                                        badKey, new CheckoutRequest(model.revision, model.expectedTotal())))
                                        .isInstanceOf(BadRequestException.class);
                            }))));
        };
    }

    private Action.Dependent<ExpectedModel> retryAction() {
        return new Action.Dependent<>() {
            @Override
            public boolean precondition(ExpectedModel state) {
                return !state.checkouts.isEmpty();
            }

            @Override
            public Arbitrary<Transformer<ExpectedModel>> transformer(ExpectedModel state) {
                Arbitrary<RecordedCheckout> recArb = Arbitraries.of(state.checkouts);
                return Arbitraries.frequencyOf(
                        Tuple.of(3, recArb.map(rec -> Transformer.mutate(
                                "retrySame(order=%d)".formatted(rec.order().getId()),
                                model -> {
                                    model.previousRevision = model.revision;
                                    CheckoutResult res = orderService.checkout(
                                            rec.key(), new CheckoutRequest(rec.cartRevision(), rec.quotedTotal()));
                                    assertThat(res.replayed()).isTrue();
                                    assertThat(res.order()).isEqualTo(rec.order());
                                }))),
                        Tuple.of(2, Combinators.combine(recArb, Arbitraries.of(true, false))
                                .as((rec, alterRev) -> Transformer.mutate(
                                        "retryAltered(order=%d,rev=%s)".formatted(rec.order().getId(), alterRev),
                                        model -> {
                                            long rev = alterRev ? rec.cartRevision() + 1 : rec.cartRevision();
                                            long total = alterRev ? rec.quotedTotal() : rec.quotedTotal() + 1;
                                            model.previousRevision = model.revision;
                                            assertThatThrownBy(() -> orderService.checkout(
                                                    rec.key(), new CheckoutRequest(rev, total)))
                                                    .isInstanceOf(ConflictException.class);
                                        }))));
            }
        };
    }

    private Action.Independent<ExpectedModel> advanceClockAction() {
        return () -> Arbitraries.of(Duration.ofMinutes(10), Duration.ofMinutes(15)).map(delta ->
                Transformer.mutate("advanceClock(+%dm)".formatted(delta.toMinutes()), model -> advanceTime(model, delta)));
    }

    private void applyQuantity(ExpectedModel model, long productId, int quantity) {
        Cart actual = cartService.setCartQuantity(productId, new SetQuantityRequest(quantity));
        model.recordQuantity(productId, quantity);
        assertCartEqualsModel(actual, model);
    }

    private void applyCoupon(ExpectedModel model, String rawCode) {
        Cart actual = cartService.selectCoupon(new SelectCouponRequest(rawCode));
        model.recordCoupon(rawCode.trim().toUpperCase(Locale.ROOT));
        assertCartEqualsModel(actual, model);
    }

    private Order applyValidCheckout(ExpectedModel model, String key) {
        long rev = model.revision;
        long total = model.expectedTotal();
        CheckoutResult result = orderService.checkout(key, new CheckoutRequest(rev, total));
        assertThat(result.replayed()).isFalse();
        assertOrderEqualsExpected(result.order(), model, rev);
        assertThat(orderService.getOrder(result.order().getId())).isEqualTo(result.order());
        model.recordCheckout(key, rev, total, result.order());
        return result.order();
    }

    private void advanceTime(ExpectedModel model, Duration delta) {
        model.previousRevision = model.revision;
        model.now = model.now.plus(delta);
        businessClock.setBase(model.now);
    }

    private ExpectedModel createFreshModel() {
        SecurityContextHolder.clearContext();
        cleanDatabase();
        businessClock.setBase(T0);

        long userId = createUserWithCart("pbt_");
        long otherUserId = createUserWithCart("other_");
        authenticate(userId);

        List<ProductSpec> products = List.of(
                seedProduct("Лампа", "Настольная лампа", 199L, true),
                seedProduct("Клавиатура", "Механическая клавиатура", 333L, true),
                seedProduct("Монитор", "Рабочий монитор", 1500L, true),
                seedProduct("Черновик", "Скрытый товар", 777L, false));

        List<CouponSpec> coupons = List.of(
                seedCoupon("SAVE15", 15, T0.plus(Duration.ofHours(1)), 2),
                seedCoupon("ONCE30", 30, T0.plus(Duration.ofHours(1)), 1),
                seedCoupon("SHORT10", 10, T0.plus(Duration.ofMinutes(10)), 5),
                seedCoupon("EXPIRED20", 20, T0.minus(Duration.ofMinutes(1)), 5),
                seedCoupon("FREE100", 100, T0.plus(Duration.ofHours(1)), 1));

        return new ExpectedModel(userId, otherUserId, products, coupons, T0);
    }

    private long createUserWithCart(String prefix) {
        String login = prefix + "%012d".formatted(++sequence);
        long id = userRepository.insert(login, "PBT User", login + "@example.com", "hash");
        cartRepository.createEmpty(id, T0);
        return id;
    }

    private ProductSpec seedProduct(String name, String description, long price, boolean published) {
        long id = adminJdbc.sql("""
                        INSERT INTO products (name, description, price, published)
                        VALUES (:name, :description, :price, :published)
                        RETURNING id
                        """)
                .param("name", name).param("description", description)
                .param("price", price).param("published", published)
                .query(Long.class).single();
        return new ProductSpec(id, name, description, price, published);
    }

    private CouponSpec seedCoupon(String code, int discountPercent, Instant expiresAt, int maxUses) {
        long id = adminJdbc.sql("""
                        INSERT INTO coupons (code, discount_percent, expires_at, max_uses, used_count)
                        VALUES (:code, :discountPercent, :expiresAt, :maxUses, 0)
                        RETURNING id
                        """)
                .param("code", code).param("discountPercent", discountPercent)
                .param("expiresAt", Timestamp.from(expiresAt)).param("maxUses", maxUses)
                .query(Long.class).single();
        return new CouponSpec(id, code, discountPercent, expiresAt, maxUses);
    }

    private void assertStateMatchesModel(ExpectedModel model) {
        assertCartEqualsModel(cartService.getCart(), model);
        Integer orders = adminJdbc.sql("SELECT count(*) FROM orders WHERE user_id = :id")
                .param("id", model.userId).query(Integer.class).single();
        assertThat(orders).isEqualTo(model.checkouts.size());

        for (CouponSpec c : model.coupons.values()) {
            Integer used = adminJdbc.sql("SELECT used_count FROM coupons WHERE id = :id")
                    .param("id", c.id()).query(Integer.class).single();
            assertThat(used).as("used_count %s", c.code())
                    .isEqualTo(model.usedCounts.get(c.code()))
                    .isLessThanOrEqualTo(c.maxUses());
        }
    }

    private void assertCartEqualsModel(Cart actual, ExpectedModel model) {
        assertThat(actual.getRevision())
                .as("Ревизия корзины должна быть монотонной")
                .isGreaterThanOrEqualTo(model.previousRevision)
                .isEqualTo(model.revision);
        assertThat(actual.getSubtotal()).isEqualTo(model.expectedSubtotal());
        assertThat(actual.getDiscount()).isEqualTo(model.expectedDiscount());
        assertThat(actual.getTotal()).isEqualTo(model.expectedTotal());
        assertThat(actual.getItems()).containsExactlyElementsOf(model.expectedLineItems());

        if (model.selectedCoupon == null) {
            assertThat(actual.getCoupon()).isNull();
        } else {
            CouponSpec c = model.coupons.get(model.selectedCoupon);
            assertThat(actual.getCoupon()).isEqualTo(new CartCoupon(c.code(), c.discountPercent(), model.eligibility(c)));
        }
    }

    private void assertOrderEqualsExpected(Order order, ExpectedModel model, long expectedRev) {
        assertThat(order.getUserId()).isEqualTo(model.userId);
        assertThat(order.getCartRevision()).isEqualTo(expectedRev);
        assertThat(order.getSubtotal()).isEqualTo(model.expectedSubtotal());
        assertThat(order.getDiscount()).isEqualTo(model.expectedDiscount());
        assertThat(order.getTotal()).isEqualTo(model.expectedTotal());
        assertThat(order.getItems()).containsExactlyElementsOf(model.expectedLineItems());
        OrderCoupon expectedCoupon = model.selectedCoupon == null ? null : new OrderCoupon(
                model.selectedCoupon, model.coupons.get(model.selectedCoupon).discountPercent());
        assertThat(order.getCoupon()).isEqualTo(expectedCoupon);
    }

    private void assertDatabaseInvariantsHold(ExpectedModel model, int chainIndex) {
        String baseline = jsonMapper.writeValueAsString(Map.of(
                "catalog", model.allProducts.stream().map(p -> Map.of(
                        "product_id", p.id(), "name", p.name(), "description", p.description(),
                        "price", p.price(), "published", p.published())).toList(),
                "coupons", model.coupons.values().stream().map(c -> Map.of(
                        "coupon_id", c.id(), "code", c.code(), "discount_percent", c.discountPercent(),
                        "expires_at", c.expiresAt().toString(), "max_uses", c.maxUses())).toList(),
                "couponCounters", model.coupons.values().stream().map(c -> Map.of(
                        "coupon_id", c.id(), "used_count", 0)).toList(),
                "orderIds", List.of()));

        List<String> violations = adminJdbc.sql("""
                        SELECT invariant_id || ':' || entity || ':' || entity_id || ':' || details::text
                        FROM check_business_invariants(CAST(:baseline AS jsonb))
                        """)
                .param("baseline", baseline).query(String.class).list();

        assertThat(violations).as("Бизнес-инварианты БД (цепочка #%d)", chainIndex).isEmpty();
    }

    private void cleanDatabase() {
        adminJdbc.sql("TRUNCATE order_items, orders, cart_items, carts, users, coupons, products CASCADE").update();
    }

    private static void authenticate(long userId) {
        Jwt jwt = Jwt.withTokenValue("pbt-token").header("alg", "HS256")
                .subject(Long.toString(userId)).issuedAt(T0).expiresAt(T0.plusSeconds(3600)).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    private String newKey() {
        return "idem-pbt-key-%012d".formatted(++sequence);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedTestClock() {
            return Clock.fixed(T0, ZoneOffset.UTC);
        }
    }

    private record ProductSpec(long id, String name, String description, long price, boolean published) {
    }

    private record CouponSpec(long id, String code, int discountPercent, Instant expiresAt, int maxUses) {
    }

    private record RecordedCheckout(String key, long cartRevision, long quotedTotal, Order order) {
    }

    /**
     * Независимая in-memory модель состояния корзины, купонов и заказов без production-калькулятора.
     */
    private static final class ExpectedModel {

        final long userId;
        final long otherUserId;
        final List<ProductSpec> allProducts;
        final List<ProductSpec> published;
        final ProductSpec draft;
        final Map<Long, ProductSpec> productsById = new LinkedHashMap<>();
        final Map<String, CouponSpec> coupons = new LinkedHashMap<>();
        final Map<String, Integer> usedCounts = new LinkedHashMap<>();
        final NavigableMap<Long, Integer> items = new TreeMap<>();
        final Set<Long> checkedOutRevisions = new TreeSet<>();
        final List<RecordedCheckout> checkouts = new ArrayList<>();

        String selectedCoupon;
        long revision = 0L;
        long previousRevision = 0L;
        Instant now;

        ExpectedModel(long userId, long otherUserId, List<ProductSpec> products, List<CouponSpec> couponList, Instant start) {
            this.userId = userId;
            this.otherUserId = otherUserId;
            this.allProducts = List.copyOf(products);
            this.published = products.stream().filter(ProductSpec::published).toList();
            this.draft = products.stream().filter(p -> !p.published()).findFirst().orElseThrow();
            products.forEach(p -> productsById.put(p.id(), p));
            couponList.forEach(c -> {
                coupons.put(c.code(), c);
                usedCounts.put(c.code(), 0);
            });
            this.now = start;
        }

        void recordQuantity(long productId, int quantity) {
            previousRevision = revision;
            Integer existing = items.get(productId);
            if (existing != null && existing == quantity) {
                return;
            }
            items.put(productId, quantity);
            revision++;
        }

        void recordCoupon(String code) {
            previousRevision = revision;
            if (code.equals(selectedCoupon)) {
                return;
            }
            selectedCoupon = code;
            revision++;
        }

        boolean canCheckoutNow() {
            return !items.isEmpty()
                    && (selectedCoupon == null || eligibility(coupons.get(selectedCoupon)) == CartCoupon.EligibilityEnum.VALID);
        }

        void recordCheckout(String key, long cartRevision, long quotedTotal, Order order) {
            previousRevision = revision;
            if (selectedCoupon != null) {
                usedCounts.computeIfPresent(selectedCoupon, (_, used) -> used + 1);
            }
            checkedOutRevisions.add(cartRevision);
            checkouts.add(new RecordedCheckout(key, cartRevision, quotedTotal, order));
            items.clear();
            selectedCoupon = null;
            revision++;
        }

        CartCoupon.EligibilityEnum eligibility(CouponSpec c) {
            if (usedCounts.get(c.code()) >= c.maxUses()) {
                return CartCoupon.EligibilityEnum.EXHAUSTED;
            }
            return !now.isBefore(c.expiresAt()) ? CartCoupon.EligibilityEnum.EXPIRED : CartCoupon.EligibilityEnum.VALID;
        }

        long expectedSubtotal() {
            BigInteger sum = BigInteger.ZERO;
            for (Map.Entry<Long, Integer> e : items.entrySet()) {
                sum = sum.add(BigInteger.valueOf(productsById.get(e.getKey()).price())
                        .multiply(BigInteger.valueOf(e.getValue())));
            }
            return sum.longValueExact();
        }

        long expectedDiscount() {
            if (selectedCoupon == null || eligibility(coupons.get(selectedCoupon)) != CartCoupon.EligibilityEnum.VALID) {
                return 0L;
            }
            return BigInteger.valueOf(expectedSubtotal())
                    .multiply(BigInteger.valueOf(coupons.get(selectedCoupon).discountPercent()))
                    .divide(BigInteger.valueOf(100))
                    .longValueExact();
        }

        long expectedTotal() {
            return expectedSubtotal() - expectedDiscount();
        }

        List<LineItem> expectedLineItems() {
            return items.entrySet().stream().map(e -> {
                ProductSpec p = productsById.get(e.getKey());
                long lineTotal = BigInteger.valueOf(p.price()).multiply(BigInteger.valueOf(e.getValue())).longValueExact();
                return new LineItem(p.id(), p.name(), e.getValue(), (int) p.price(), lineTotal);
            }).toList();
        }
    }
}
