package lab.control.runner;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * План одной пользовательской сессии (benign-эпизода) со своим виртуальным IP и именем профиля.
 */
public record BenignSession(String profile, String family, String clientIp, List<BenignAction> actions) {
    public static final String CUSTOM_PROFILE = "custom";
    private static final Pattern PROFILE_NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,47}");
    private static final Pattern FAMILY_NAME = Pattern.compile("[A-Z0-9_]{2,48}");

    public BenignSession {
        if (profile == null || !PROFILE_NAME.matcher(profile).matches()) {
            throw new IllegalArgumentException("Profile must match [a-z0-9][a-z0-9_-]{0,47}");
        }
        if (family != null && !FAMILY_NAME.matcher(family).matches()) {
            throw new IllegalArgumentException("Family must match [A-Z0-9_]{2,48}");
        }
        if (clientIp == null || clientIp.isBlank() || clientIp.length() < 2 || clientIp.length() > 45) {
            throw new IllegalArgumentException("Client IP must be 2..45 non-blank characters");
        }
        if (actions == null || actions.isEmpty()) {
            throw new IllegalArgumentException("Benign session must start with login or register");
        }
        actions = List.copyOf(actions);
        BenignAction first = actions.getFirst();
        if (!(first instanceof BenignAction.Login || first instanceof BenignAction.Register)) {
            throw new IllegalArgumentException("Benign session must start with login or register");
        }
        validateSequence(actions);
    }

    public BenignSession(String profile, String clientIp, List<BenignAction> actions) {
        this(profile, null, clientIp, actions);
    }

    public BenignSession(String clientIp, List<BenignAction> actions) {
        this(CUSTOM_PROFILE, null, clientIp, actions);
    }

    public BenignSession withFamily(String targetFamily) {
        return new BenignSession(profile, targetFamily, clientIp, actions);
    }

    /**
     * Маршрут v0: вход, просмотр каталога, добавление товара в корзину.
     */
    public static BenignSession shopper(String clientIp, String login, String password,
                                        String query, long productId, int quantity) {
        return new BenignSession("shopper", clientIp, List.of(
                new BenignAction.Login(login, password),
                new BenignAction.BrowseCatalog(query),
                new BenignAction.SetCartItem(productId, quantity)));
    }

    private static void validateSequence(List<BenignAction> actions) {
        boolean authenticated = false;
        String currentLogin = null;
        String registeredLogin = null;
        boolean hasCartState = false;
        int checkouts = 0;

        for (BenignAction action : actions) {
            switch (action) {
                case BenignAction.Register register -> {
                    if (register.expectedStatus() == 201) {
                        registeredLogin = register.login().trim().toLowerCase(Locale.ROOT);
                    }
                }
                case BenignAction.Login login -> {
                    authenticated = login.authenticatesOnContinue();
                    if (login.canAuthenticate() && !login.login().equals(currentLogin)) {
                        currentLogin = login.login();
                        if (!Objects.equals(currentLogin, registeredLogin)) {
                            registeredLogin = null;
                        }
                        hasCartState = false;
                        checkouts = 0;
                    }
                }
                case BenignAction.GetProfile profile -> {
                    requireAuthenticated(authenticated, "GetProfile");
                    if (profile.userId() == null && !Objects.equals(currentLogin, registeredLogin)) {
                        throw new IllegalArgumentException("Registered profile lookup requires prior Register(201)");
                    }
                }
                case BenignAction.BrowseCatalog _ -> requireAuthenticated(authenticated, "BrowseCatalog");
                case BenignAction.GetCart _, BenignAction.SetCartItem _ -> {
                    requireAuthenticated(authenticated, "Cart operation");
                    hasCartState = true;
                }
                case BenignAction.SelectCoupon coupon -> {
                    requireAuthenticated(authenticated, "SelectCoupon");
                    if (coupon.expectedStatus() == 200) {
                        hasCartState = true;
                    }
                }
                case BenignAction.Checkout _ -> {
                    requireAuthenticated(authenticated, "Checkout");
                    if (!hasCartState) {
                        throw new IllegalArgumentException("Checkout requires a prior cart state step");
                    }
                    checkouts++;
                    hasCartState = false;
                }
                case BenignAction.RetryCheckout _ -> {
                    requireAuthenticated(authenticated, "RetryCheckout");
                    if (checkouts == 0) {
                        throw new IllegalArgumentException("RetryCheckout requires a prior Checkout");
                    }
                }
                case BenignAction.GetOrder order -> {
                    requireAuthenticated(authenticated, "GetOrder");
                    if (order.orderId() == null) {
                        if (checkouts == 0) {
                            throw new IllegalArgumentException("Session order lookup requires a prior Checkout");
                        }
                        if (order.createdOrderIndex() != null && order.createdOrderIndex() >= checkouts) {
                            throw new IllegalArgumentException("Created order index exceeds prior checkouts");
                        }
                    }
                }
            }
        }
    }

    private static void requireAuthenticated(boolean authenticated, String actionName) {
        if (!authenticated) {
            throw new IllegalArgumentException(actionName + " requires a prior authenticating Login");
        }
    }
}
