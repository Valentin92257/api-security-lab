package lab.control.runner;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Доменные действия плана легитимного пользователя.
 * <br>
 * Каждое действие задаёт ожидаемый HTTP-статус (или набор допустимых статусов для {@link Login},
 * например {@code 200}/{@code 429} на границе login limiter), а межшаговое состояние
 * ({@code token}, {@code cartRevision}, {@code cartTotal}, созданные заказы) хранится в приватном
 * {@code SessionState} класса {@link BenignUserScenario}.
 */
public sealed interface BenignAction {
    long MAX_ID = 9007199254740991L;
    int MAX_QUERY_LENGTH = 120;
    int MAX_QUANTITY = 99;
    int MIN_PASSWORD_BYTES = 8;
    int MAX_PASSWORD_BYTES = 72;

    record Login(String login, String password, Set<Integer> expectedStatuses) implements BenignAction {
        private static final Pattern LOGIN = Pattern.compile("[a-z0-9_]{3,32}");
        private static final Set<Integer> ALLOWED_STATUSES = Set.of(200, 400, 401, 429);

        public Login {
            Objects.requireNonNull(login);
            Objects.requireNonNull(password);
            if (expectedStatuses == null || expectedStatuses.isEmpty()
                    || !ALLOWED_STATUSES.containsAll(expectedStatuses)) {
                throw new IllegalArgumentException("Unsupported expected login statuses");
            }
            expectedStatuses = Set.copyOf(expectedStatuses);
            int passwordBytes = password.getBytes(StandardCharsets.UTF_8).length;
            if (expectedStatuses.contains(400)) {
                if (login.isEmpty() || passwordBytes < 1 || passwordBytes > MAX_PASSWORD_BYTES) {
                    throw new IllegalArgumentException("Invalid benign login input");
                }
            } else if (!LOGIN.matcher(login).matches()
                    || passwordBytes < MIN_PASSWORD_BYTES || passwordBytes > MAX_PASSWORD_BYTES) {
                throw new IllegalArgumentException("Invalid benign login credentials");
            }
        }

        public Login(String login, String password) {
            this(login, password, Set.of(200));
        }

        public static Login expecting(String login, String password, int... statuses) {
            if (statuses == null || statuses.length == 0) {
                throw new IllegalArgumentException("Expected statuses must not be empty");
            }
            return new Login(login, password, Set.of(Arrays.stream(statuses).boxed().toArray(Integer[]::new)));
        }

        public boolean canAuthenticate() {
            return expectedStatuses.contains(200);
        }

        /**
         * {@code true}, если любой ожидаемый исход, после которого сессия продолжается,
         * гарантирует получение токена ({@code 429} завершает сессию штатно).
         */
        public boolean authenticatesOnContinue() {
            return expectedStatuses.contains(200)
                    && expectedStatuses.stream().allMatch(status -> status == 200 || status == 429);
        }

        @Override
        public String toString() {
            return "Login[login=" + login + ", expectedStatuses=" + expectedStatuses + "]";
        }
    }

    /**
     * Регистрация нового пользователя; поддерживает ожидаемые ошибки ввода ({@code 400}) и конфликты ({@code 409}).
     */
    record Register(String login, String password, String name, String email, int expectedStatus)
            implements BenignAction {
        private static final Pattern LOGIN = Pattern.compile("[a-z0-9_]{3,32}");
        private static final Set<Integer> ALLOWED_STATUSES = Set.of(201, 400, 409);

        public Register {
            Objects.requireNonNull(login);
            Objects.requireNonNull(password);
            Objects.requireNonNull(name);
            Objects.requireNonNull(email);
            if (!ALLOWED_STATUSES.contains(expectedStatus)) {
                throw new IllegalArgumentException("Unsupported expected register status: " + expectedStatus);
            }
            int passwordBytes = password.getBytes(StandardCharsets.UTF_8).length;
            if (login.isEmpty() || name.isEmpty() || email.isEmpty()
                    || passwordBytes < 1 || passwordBytes > MAX_PASSWORD_BYTES) {
                throw new IllegalArgumentException("Invalid benign register input");
            }
            if (expectedStatus != 400) {
                String normalizedLogin = login.trim().toLowerCase(Locale.ROOT);
                if (!LOGIN.matcher(normalizedLogin).matches()
                        || passwordBytes < MIN_PASSWORD_BYTES
                        || name.isBlank() || name.trim().length() > 100
                        || email.isBlank() || email.trim().length() > 254) {
                    throw new IllegalArgumentException("Invalid benign register credentials");
                }
            }
        }

        public Register(String login, String password, String name, String email) {
            this(login, password, name, email, 201);
        }

        @Override
        public String toString() {
            return "Register[login=" + login + ", expectedStatus=" + expectedStatus + "]";
        }
    }

    /**
     * Просмотр собственного профиля. {@code userId == null} означает профиль пользователя,
     * зарегистрированного ранее в этой же сессии.
     */
    record GetProfile(Long userId) implements BenignAction {
        public GetProfile {
            if (userId != null && (userId < 1 || userId > MAX_ID)) {
                throw new IllegalArgumentException("Invalid profile userId");
            }
        }

        public static GetProfile registered() {
            return new GetProfile(null);
        }
    }

    /**
     * Просмотр каталога; {@code null} или пустая строка означает запрос без параметра {@code q}.
     */
    record BrowseCatalog(String query) implements BenignAction {
        public BrowseCatalog {
            if (query != null && query.length() > MAX_QUERY_LENGTH) {
                throw new IllegalArgumentException("Catalog search query must not exceed " + MAX_QUERY_LENGTH + " chars");
            }
        }
    }

    record GetCart() implements BenignAction {
    }

    record SetCartItem(long productId, int quantity) implements BenignAction {
        public SetCartItem {
            if (productId < 1 || productId > MAX_ID || quantity < 1 || quantity > MAX_QUANTITY) {
                throw new IllegalArgumentException("Invalid cart item parameters");
            }
        }
    }

    /**
     * Выбор промокода в корзине; поддерживает валидный/просроченный код ({@code 200}) и опечатку ({@code 404}).
     */
    record SelectCoupon(String code, int expectedStatus) implements BenignAction {
        private static final Pattern COUPON_CODE = Pattern.compile("[A-Za-z0-9_-]{1,32}");
        private static final Set<Integer> ALLOWED_STATUSES = Set.of(200, 404);

        public SelectCoupon {
            Objects.requireNonNull(code);
            if (!ALLOWED_STATUSES.contains(expectedStatus)) {
                throw new IllegalArgumentException("Unsupported expected coupon status: " + expectedStatus);
            }
            if (code.isEmpty() || code.length() > 64 || !COUPON_CODE.matcher(code.trim()).matches()) {
                throw new IllegalArgumentException("Invalid coupon code format");
            }
        }

        public SelectCoupon(String code) {
            this(code, 200);
        }
    }

    /**
     * Оформление заказа по текущему {@code cartRevision} и {@code total} из {@code SessionState}.
     */
    record Checkout(String idempotencyKey) implements BenignAction {
        private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._-]{16,128}");

        public Checkout {
            if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
                throw new IllegalArgumentException("Invalid checkout Idempotency-Key");
            }
        }
    }

    /**
     * Безопасный технический повтор последнего {@link Checkout} с тем же ключом идемпотентности и телом.
     */
    record RetryCheckout() implements BenignAction {
    }

    /**
     * Просмотр собственного заказа по явному {@code orderId} либо по заказу, созданному
     * ранее в текущей сессии ({@link #created(int)} или {@link #latest()}).
     */
    record GetOrder(Long orderId, Integer createdOrderIndex) implements BenignAction {
        public GetOrder {
            if (orderId != null) {
                if (createdOrderIndex != null || orderId < 1 || orderId > MAX_ID) {
                    throw new IllegalArgumentException("Invalid explicit order lookup parameters");
                }
            } else if (createdOrderIndex != null && createdOrderIndex < 0) {
                throw new IllegalArgumentException("Invalid session order lookup parameters");
            }
        }

        public static GetOrder byId(long orderId) {
            return new GetOrder(orderId, null);
        }

        public static GetOrder created(int index) {
            return new GetOrder(null, index);
        }

        public static GetOrder latest() {
            return new GetOrder(null, null);
        }
    }
}
