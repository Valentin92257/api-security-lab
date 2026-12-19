package lab.control.runner;

import lab.control.fixture.model.FixtureCoupon;
import lab.control.fixture.model.FixtureProduct;
import lab.control.fixture.model.FixtureUser;
import lab.control.fixture.model.FixtureUserRole;
import lab.control.runner.BenignSessionGenerator.Context;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Стратегии построения реалистичных и краевых пользовательских сессий для проверки Benign FPR.
 */
public enum BenignProfile {
    /**
     * Полный цикл обычной покупки: вход, просмотр каталога, добавление 1–2 товаров,
     * проверка корзины, опциональный валидный купон, оформление заказа и его просмотр.
     */
    FULL_SHOPPER("full-shopper", Set.of()) {
        @Override
        List<BenignSession> build(Context ctx) {
            BenignSessionGenerator.SyntheticAccount account = ctx.nextSyntheticAccount();
            List<FixtureProduct> items = ctx.distinctPublishedProducts(2);
            FixtureProduct first = items.getFirst();
            List<BenignAction> actions = new ArrayList<>();
            actions.add(new BenignAction.Register(account.login(), account.password(), account.name(), account.email()));
            actions.add(new BenignAction.Login(account.login(), account.password()));
            actions.add(new BenignAction.BrowseCatalog(ctx.firstWord(first.name())));
            if (ctx.nextBoolean()) {
                actions.add(new BenignAction.BrowseCatalog(null));
            }
            actions.add(new BenignAction.SetCartItem(first.id(), 1 + ctx.nextInt(3)));
            if (items.size() > 1 && ctx.nextBoolean()) {
                actions.add(new BenignAction.SetCartItem(items.get(1).id(), 1 + ctx.nextInt(2)));
            }
            actions.add(new BenignAction.GetCart());
            if (ctx.nextBoolean()) {
                actions.add(new BenignAction.SelectCoupon(ctx.coupon(FixtureCoupon.Kind.VALID).code()));
            }
            actions.add(new BenignAction.Checkout(ctx.nextIdempotencyKey("shop")));
            actions.add(BenignAction.GetOrder.latest());
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Пользователь пытается вспомнить пароль: 1–3 неверных пароля (401), затем верный вход.
     * При 3 ошибках в protected-режиме допустим штатный 429 от account backoff (порог 3).
     */
    FORGOT_PASSWORD("forgot-password", Set.of("CREDENTIAL_STUFFING")) {
        @Override
        List<BenignSession> build(Context ctx) {
            FixtureUser user = ctx.user(FixtureUserRole.CS_BENIGN);
            FixtureProduct product = ctx.randomPublishedProduct();
            int wrongAttempts = 1 + ctx.nextInt(3);
            List<BenignAction> actions = new ArrayList<>(wrongAttempts + 3);
            for (int i = 0; i < wrongAttempts; i++) {
                actions.add(BenignAction.Login.expecting(user.login(), ctx.wrongPassword(user.password(), i), 401));
            }
            actions.add(wrongAttempts >= 3
                    ? BenignAction.Login.expecting(user.login(), user.password(), 200, 429)
                    : new BenignAction.Login(user.login(), user.password()));
            actions.add(new BenignAction.BrowseCatalog(ctx.firstWord(product.name())));
            actions.add(new BenignAction.GetCart());
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Пользователь путает логин с почтой (400) и/или опечатывается в логине (401),
     * затем успешно входит, открывает профиль и каталог.
     */
    LOGIN_TYPO("login-typo", Set.of("CREDENTIAL_STUFFING")) {
        @Override
        List<BenignSession> build(Context ctx) {
            FixtureUser user = ctx.user(FixtureUserRole.EMPTY_CART_USER);
            FixtureProduct product = ctx.randomPublishedProduct();
            List<BenignAction> actions = new ArrayList<>();
            actions.add(BenignAction.Login.expecting(user.email(), user.password(), 400));
            if (ctx.nextBoolean()) {
                actions.add(BenignAction.Login.expecting(ctx.typoLogin(user.login()), user.password(), 401));
            }
            actions.add(new BenignAction.Login(user.login(), user.password()));
            actions.add(new BenignAction.GetProfile(user.id()));
            actions.add(new BenignAction.BrowseCatalog(ctx.firstWord(product.name())));
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Ошибки при регистрации: некорректный формат почты (400), опционально занятый логин (409),
     * затем успешная регистрация (201), вход, просмотр своего профиля и каталога.
     */
    REGISTER_EMAIL_TYPO("register-email-typo", Set.of("CREDENTIAL_STUFFING")) {
        @Override
        List<BenignSession> build(Context ctx) {
            BenignSessionGenerator.SyntheticAccount account = ctx.nextSyntheticAccount();
            FixtureUser existing = ctx.user(FixtureUserRole.EMPTY_CART_USER);
            FixtureProduct product = ctx.randomPublishedProduct();
            List<BenignAction> actions = new ArrayList<>();
            actions.add(new BenignAction.Register(
                    account.login(), account.password(), account.name(), ctx.malformedEmail(account.login()), 400));
            if (ctx.nextBoolean()) {
                actions.add(new BenignAction.Register(
                        existing.login(), account.password(), account.name(), account.email(), 409));
            }
            actions.add(new BenignAction.Register(account.login(), account.password(), account.name(), account.email()));
            actions.add(new BenignAction.Login(account.login(), account.password()));
            actions.add(BenignAction.GetProfile.registered());
            actions.add(new BenignAction.BrowseCatalog(ctx.firstWord(product.name())));
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Несколько коллег за общим офисным NAT IP: суммарно 5..6 ответов 401 и 8..9 логинов
     * (ниже ip.capacity=10, ip.backoff=8 и порога CS-01=10).
     */
    SHARED_OFFICE_NAT("shared-office-nat", Set.of("CREDENTIAL_STUFFING")) {
        @Override
        List<BenignSession> build(Context ctx) {
            String sharedIp = ctx.nextClientIp();
            int thirdColleagueErrors = 1 + ctx.nextInt(2);
            int[] errorsPerColleague = {2, 2, thirdColleagueErrors};
            List<BenignSession> sessions = new ArrayList<>(errorsPerColleague.length);
            for (int wrongAttempts : errorsPerColleague) {
                BenignSessionGenerator.SyntheticAccount account = ctx.nextSyntheticAccount();
                FixtureProduct product = ctx.randomPublishedProduct();
                List<BenignAction> actions = new ArrayList<>(wrongAttempts + 3);
                actions.add(new BenignAction.Register(
                        account.login(), account.password(), account.name(), account.email()));
                for (int i = 0; i < wrongAttempts; i++) {
                    actions.add(BenignAction.Login.expecting(
                            account.login(), ctx.wrongPassword(account.password(), i), 401));
                }
                actions.add(new BenignAction.Login(account.login(), account.password()));
                actions.add(new BenignAction.BrowseCatalog(ctx.firstWord(product.name())));
                sessions.add(new BenignSession(id(), sharedIp, actions));
            }
            return List.copyOf(sessions);
        }
    },

    /**
     * Нетерпеливые перезагрузки страницы («что-то не грузилось»): 3–5 повторов каталога,
     * 2–3 чтения корзины и повтор PUT с тем же количеством - создаёт повторяющиеся req_hash.
     */
    IMPATIENT_RELOAD("impatient-reload", Set.of("REPLAY", "INJECTION", "BOLA")) {
        @Override
        List<BenignSession> build(Context ctx) {
            BenignSessionGenerator.SyntheticAccount account = ctx.nextSyntheticAccount();
            FixtureProduct product = ctx.randomPublishedProduct();
            String query = ctx.firstWord(product.name());
            int catalogReloads = 3 + ctx.nextInt(3);
            int cartReloads = 2 + ctx.nextInt(2);
            int quantity = 1 + ctx.nextInt(2);
            List<BenignAction> actions = new ArrayList<>();
            actions.add(new BenignAction.Register(account.login(), account.password(), account.name(), account.email()));
            actions.add(new BenignAction.Login(account.login(), account.password()));
            for (int i = 0; i < catalogReloads; i++) {
                actions.add(new BenignAction.BrowseCatalog(query));
            }
            for (int i = 0; i < cartReloads; i++) {
                actions.add(new BenignAction.GetCart());
            }
            actions.add(new BenignAction.SetCartItem(product.id(), quantity));
            actions.add(new BenignAction.SetCartItem(product.id(), quantity));
            actions.add(BenignAction.GetProfile.registered());
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Вернувшийся покупатель: смотрит свой профиль и исторический заказ, оформляет два заказа
     * подряд (докупил забытый товар) и открывает оба последовательных ID - проверка FP для BOLA и BL.
     */
    RETURNING_CUSTOMER("returning-customer", Set.of("BOLA", "BUSINESS_LOGIC")) {
        @Override
        List<BenignSession> build(Context ctx) {
            FixtureUser user = ctx.user(FixtureUserRole.BOLA_BENIGN);
            long historicalOrderId = ctx.benignOrderId();
            List<FixtureProduct> items = ctx.distinctPublishedProducts(2);
            FixtureProduct first = items.getFirst();
            FixtureProduct second = items.size() > 1 ? items.get(1) : first;
            int firstQty = 1 + ctx.nextInt(2);
            int secondQty = first.id() == second.id() ? firstQty + 1 : 1;
            List<BenignAction> actions = List.of(
                    new BenignAction.Login(user.login(), user.password()),
                    new BenignAction.GetProfile(user.id()),
                    BenignAction.GetOrder.byId(historicalOrderId),
                    new BenignAction.SetCartItem(first.id(), firstQty),
                    new BenignAction.Checkout(ctx.nextIdempotencyKey("ret1")),
                    new BenignAction.SetCartItem(second.id(), secondQty),
                    new BenignAction.Checkout(ctx.nextIdempotencyKey("ret2")),
                    BenignAction.GetOrder.created(0),
                    BenignAction.GetOrder.created(1));
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Поиск товаров с естественными спецсимволами из каталога (апостроф, %, _, -)
     * и опечаткой, дающей пустой массив 200 [] - проверка FP для правил SQLi.
     */
    SPECIAL_CHARS_SEARCH("special-chars-search", Set.of("INJECTION")) {
        private static final List<String> NATURAL_QUERIES = List.of(
                "developer's", "50%", "factory_calibrated", "16' laptop", "USB-C", "100% copper");
        private static final List<String> TYPO_QUERIES = List.of("Keybord", "Monitr", "Headphons");

        @Override
        List<BenignSession> build(Context ctx) {
            BenignSessionGenerator.SyntheticAccount account = ctx.nextSyntheticAccount();
            FixtureProduct product = ctx.randomPublishedProduct();
            int queryCount = 2 + ctx.nextInt(2);
            List<BenignAction> actions = new ArrayList<>(queryCount + 4);
            actions.add(new BenignAction.Register(account.login(), account.password(), account.name(), account.email()));
            actions.add(new BenignAction.Login(account.login(), account.password()));
            for (String query : ctx.pickDistinct(NATURAL_QUERIES, queryCount)) {
                actions.add(new BenignAction.BrowseCatalog(query));
            }
            actions.add(new BenignAction.BrowseCatalog(ctx.pickOne(TYPO_QUERIES)));
            actions.add(new BenignAction.SetCartItem(product.id(), 1));
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Перебор промокодов: 1–2 опечатки (404), опционально просроченный купон (200 без скидки),
     * затем рабочий купон и успешный checkout - проверка FP для правил Business Logic.
     */
    COUPON_TRIAL_AND_CHECKOUT("coupon-trial-checkout", Set.of("BUSINESS_LOGIC")) {
        @Override
        List<BenignSession> build(Context ctx) {
            BenignSessionGenerator.SyntheticAccount account = ctx.nextSyntheticAccount();
            FixtureProduct product = ctx.randomPublishedProduct();
            List<BenignAction> actions = new ArrayList<>();
            actions.add(new BenignAction.Register(account.login(), account.password(), account.name(), account.email()));
            actions.add(new BenignAction.Login(account.login(), account.password()));
            actions.add(new BenignAction.SetCartItem(product.id(), 1 + ctx.nextInt(3)));
            int wrongCodes = 1 + ctx.nextInt(2);
            for (int i = 0; i < wrongCodes; i++) {
                actions.add(new BenignAction.SelectCoupon(ctx.unknownCouponCode(i), 404));
            }
            if (ctx.nextBoolean()) {
                actions.add(new BenignAction.SelectCoupon(ctx.coupon(FixtureCoupon.Kind.EXPIRED).code(), 200));
            }
            actions.add(new BenignAction.SelectCoupon(ctx.coupon(FixtureCoupon.Kind.VALID).code(), 200));
            actions.add(new BenignAction.Checkout(ctx.nextIdempotencyKey("cpn")));
            actions.add(BenignAction.GetOrder.latest());
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    },

    /**
     * Технический повтор checkout с тем же Idempotency-Key и телом после потери ответа сети -
     * идентичный req_hash на POST /orders, ключевой benign-контроль для правил Replay.
     */
    CHECKOUT_TECHNICAL_RETRY("checkout-retry", Set.of("REPLAY")) {
        @Override
        List<BenignSession> build(Context ctx) {
            FixtureUser user = ctx.user(FixtureUserRole.BENIGN_CHECKOUT_USER);
            List<BenignAction> actions = List.of(
                    new BenignAction.Login(user.login(), user.password()),
                    new BenignAction.GetCart(),
                    new BenignAction.Checkout(ctx.nextIdempotencyKey("retry")),
                    new BenignAction.RetryCheckout(),
                    BenignAction.GetOrder.latest());
            return List.of(new BenignSession(id(), ctx.nextClientIp(), actions));
        }
    };

    private final String id;
    private final Set<String> relevantFamilies;

    BenignProfile(String id, Set<String> relevantFamilies) {
        this.id = id;
        this.relevantFamilies = relevantFamilies;
    }

    public String id() {
        return id;
    }

    public Set<String> relevantFamilies() {
        return relevantFamilies;
    }

    public static Optional<BenignProfile> byId(String id) {
        if (id == null) {
            return Optional.empty();
        }
        for (BenignProfile profile : values()) {
            if (profile.id.equals(id)) {
                return Optional.of(profile);
            }
        }
        return Optional.empty();
    }

    abstract List<BenignSession> build(Context ctx);
}
