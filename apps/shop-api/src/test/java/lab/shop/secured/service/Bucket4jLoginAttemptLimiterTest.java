package lab.shop.secured.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import lab.shop.api.exception.RateLimitedException;
import lab.shop.api.exception.ServiceUnavailableException;
import lab.shop.api.security.AdjustableLimiterClockConfig.MutableClock;
import lab.shop.application.BusinessClock;
import lab.shop.application.ShopImplementation;
import lab.shop.application.ShopMode;
import lab.shop.application.service.LoginAttemptLimiter;
import lab.shop.runtime.RuntimeProperties;
import lab.shop.runtime.RuntimeStateManager;
import lab.shop.vulnerable.service.NoOpLoginAttemptLimiter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Bucket4jLoginAttemptLimiterTest {

    private static final String SECRET = "secret-at-least-32-characters-long!!";
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    @DisplayName("Ключи IP и аккаунта ограничиваются независимо")
    void ipAndAccountAreIndependent() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        fail(limiter, "198.51.100.1", "alice");
        fail(limiter, "198.51.100.2", "alice");
        fail(limiter, "198.51.100.3", "alice");

        assertThatThrownBy(() -> limiter.acquire("198.51.100.4", "alice", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);

        try (LoginAttemptLimiter.AttemptPermit ignored = limiter.acquire("198.51.100.1", "bob", UUID.randomUUID())) {
            assertThat(ignored).isNotNull();
        }
    }

    @Test
    @DisplayName("Успешный вход сбрасывает backoff только аккаунта")
    void successResetsOnlyAccountBackoff() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        fail(limiter, "198.51.100.1", "alice");
        fail(limiter, "198.51.100.2", "alice");
        success(limiter, "198.51.100.3", "alice");
        fail(limiter, "198.51.100.4", "alice");
        fail(limiter, "198.51.100.5", "alice");

        clock.advance(Duration.ofMinutes(1));

        try (LoginAttemptLimiter.AttemptPermit ignored = limiter.acquire("198.51.100.6", "alice", UUID.randomUUID())) {
            assertThat(ignored).isNotNull();
        }
    }

    @Test
    @DisplayName("Успешный вход не сбрасывает счётчик ошибок IP")
    void successDoesNotResetIpFailures() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        for (int i = 0; i < 7; i++) {
            fail(limiter, "198.51.100.1", "user-" + i);
        }
        success(limiter, "198.51.100.1", "successful");
        fail(limiter, "198.51.100.1", "user-8");

        assertThatThrownBy(() -> limiter.acquire("198.51.100.1", "user-9", UUID.randomUUID()))
                .isInstanceOfSatisfying(RateLimitedException.class,
                        ex -> assertThat(ex.retryAfterSeconds()).isEqualTo(2L));
    }

    @Test
    @DisplayName("Backoff IP включается после порога и сообщает Retry-After")
    void ipBackoffAfterThreshold() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        for (int i = 0; i < 8; i++) {
            fail(limiter, "198.51.100.1", "user-" + i);
        }

        assertThatThrownBy(() -> limiter.acquire("198.51.100.1", "user-9", UUID.randomUUID()))
                .isInstanceOfSatisfying(RateLimitedException.class,
                        ex -> assertThat(ex.retryAfterSeconds()).isEqualTo(2L));
    }

    @Test
    @DisplayName("IP backoff не создаёт account-ключи и не исчерпывает key budget")
    void ipBackoffDoesNotCreateAccountKeys() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(10), clock);

        for (int i = 0; i < 8; i++) {
            fail(limiter, "198.51.100.1", "user-" + i);
        }

        assertThatThrownBy(() -> limiter.acquire("198.51.100.1", "ghost1", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);
        assertThatThrownBy(() -> limiter.acquire("198.51.100.1", "ghost2", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);
    }

    @Test
    @DisplayName("Исчерпание capacity возвращает 429 с положительным Retry-After")
    void exhaustedCapacityIsRateLimited() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        for (int i = 0; i < 10; i++) {
            try (LoginAttemptLimiter.AttemptPermit ignored =
                         limiter.acquire("198.51.100.1", "user-" + i, UUID.randomUUID())) {
                assertThat(ignored).isNotNull();
            }
        }

        assertThatThrownBy(() -> limiter.acquire("198.51.100.1", "user-11", UUID.randomUUID()))
                .isInstanceOfSatisfying(RateLimitedException.class,
                        ex -> assertThat(ex.retryAfterSeconds()).isGreaterThanOrEqualTo(1L));
    }

    @Test
    @DisplayName("Экспоненциальный backoff аккаунта растёт и ограничивается потолком")
    void accountBackoffGrowsAndIsCapped() {
        MutableClock clock = new MutableClock(T0);
        LoginLimiterProperties properties = new LoginLimiterProperties(
                SECRET, "login-limit-v1", 10_000, Duration.ofMinutes(10), 64, Duration.ofMillis(50),
                bucket(10, 10, Duration.ofMinutes(1), 8),
                new LoginLimiterProperties.BucketPolicy(
                        5, 5, Duration.ofSeconds(1), 3, Duration.ofSeconds(2), Duration.ofSeconds(5)));
        Bucket4jLoginAttemptLimiter limiter = limiter(properties, clock);

        fail(limiter, "198.51.100.1", "alice");
        fail(limiter, "198.51.100.2", "alice");
        fail(limiter, "198.51.100.3", "alice");
        assertBackoff(limiter, 2L);

        clock.advance(Duration.ofSeconds(2));
        fail(limiter, "198.51.100.4", "alice");
        assertBackoff(limiter, 4L);

        clock.advance(Duration.ofSeconds(4));
        fail(limiter, "198.51.100.5", "alice");
        assertBackoff(limiter, 5L);

        clock.advance(Duration.ofSeconds(5));
        fail(limiter, "198.51.100.6", "alice");
        assertBackoff(limiter, 5L);
    }

    @Test
    @DisplayName("Перегрузка maxPendingRequests возвращает 429 с Retry-After 1 и освобождает слот")
    void inFlightLimitIsRateLimited() {
        MutableClock clock = new MutableClock(T0);
        LoginLimiterProperties properties = new LoginLimiterProperties(
                SECRET, "login-limit-v1", 10_000, Duration.ofMinutes(10), 1, Duration.ofMillis(20),
                bucket(10, 10, Duration.ofMinutes(1), 8),
                bucket(5, 5, Duration.ofMinutes(1), 3));
        Bucket4jLoginAttemptLimiter limiter = limiter(properties, clock);

        try (LoginAttemptLimiter.AttemptPermit _ = limiter.acquire("198.51.100.1", "alice", UUID.randomUUID())) {
            assertThatThrownBy(() -> limiter.acquire("198.51.100.2", "bob", UUID.randomUUID()))
                    .isInstanceOfSatisfying(RateLimitedException.class,
                            ex -> assertThat(ex.retryAfterSeconds()).isEqualTo(1L));
        }

        try (LoginAttemptLimiter.AttemptPermit ignored =
                     limiter.acquire("198.51.100.2", "bob", UUID.randomUUID())) {
            assertThat(ignored).isNotNull();
        }
    }

    @Test
    @DisplayName("Исчерпание бюджета ключей закрывает прогон и возвращает 503")
    void keyBudgetExhaustionClosesRun() {
        MutableClock clock = new MutableClock(T0);
        BusinessClock businessClock = new BusinessClock(clock);
        RuntimeStateManager manager = new RuntimeStateManager(
                () -> ShopMode.PROTECTED,
                new RuntimeProperties("", false, Duration.ofSeconds(5)),
                businessClock);
        Bucket4jLoginAttemptLimiter limiter = new Bucket4jLoginAttemptLimiter(properties(1), manager, clock);
        manager.addRunLifecycleListener(limiter);

        UUID runId = UUID.randomUUID();
        manager.prepare(runId, new RuntimeStateManager.RunContext(
                ShopMode.PROTECTED, clock.instant(), clock.instant().plusSeconds(3600)));

        assertThatThrownBy(() -> limiter.acquire("198.51.100.1", "alice", UUID.randomUUID()))
                .isInstanceOf(ServiceUnavailableException.class);
        assertThat(manager.getStatus(runId).state()).isEqualTo(RuntimeStateManager.State.ERROR);
    }

    @Test
    @DisplayName("Подготовка нового прогона сбрасывает лимиты предыдущего")
    void newRunResetsLimits() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        limiter.onRunPrepared(UUID.randomUUID());
        fail(limiter, "198.51.100.1", "alice");
        fail(limiter, "198.51.100.2", "alice");
        fail(limiter, "198.51.100.3", "alice");
        assertThatThrownBy(() -> limiter.acquire("198.51.100.4", "alice", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);

        limiter.onRunPrepared(UUID.randomUUID());

        try (LoginAttemptLimiter.AttemptPermit ignored =
                     limiter.acquire("198.51.100.4", "alice", UUID.randomUUID())) {
            assertThat(ignored).isNotNull();
        }
    }

    @Test
    @DisplayName("Permit старого прогона не влияет на новый прогон")
    void oldPermitIsIgnoredAfterRunReset() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        limiter.onRunPrepared(UUID.randomUUID());
        LoginAttemptLimiter.AttemptPermit oldPermit =
                limiter.acquire("198.51.100.1", "alice", UUID.randomUUID());
        limiter.onRunPrepared(UUID.randomUUID());
        oldPermit.recordFailure();
        oldPermit.close();

        try (LoginAttemptLimiter.AttemptPermit ignored =
                     limiter.acquire("198.51.100.2", "alice", UUID.randomUUID())) {
            assertThat(ignored).isNotNull();
        }
    }

    @Test
    @DisplayName("IPv6-адреса канонизируются в один ключ")
    void ipv6IsCanonicalized() {
        MutableClock clock = new MutableClock(T0);
        LoginLimiterProperties properties = new LoginLimiterProperties(
                SECRET, "login-limit-v1", 10_000, Duration.ofMinutes(10), 64, Duration.ofMillis(50),
                bucket(1, 1, Duration.ofMinutes(1), 8),
                bucket(5, 5, Duration.ofMinutes(1), 3));
        Bucket4jLoginAttemptLimiter limiter = limiter(properties, clock);

        try (LoginAttemptLimiter.AttemptPermit ignored =
                     limiter.acquire("2001:0db8::1", "alice", UUID.randomUUID())) {
            assertThat(ignored).isNotNull();
        }

        assertThatThrownBy(() -> limiter.acquire("2001:db8::1", "bob", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);
    }

    @Test
    @DisplayName("TTL очищает только неактивные восстановленные ключи и не вытесняет активные ограничения")
    void cleanupEvictsOnlyExpiredInactiveKeysAndPreservesActiveRestrictions() {
        MutableClock clock = new MutableClock(T0);
        LoginLimiterProperties properties = new LoginLimiterProperties(
                SECRET, "login-limit-v1", 2, Duration.ofMinutes(10), 64, Duration.ofMillis(50),
                bucket(10, 10, Duration.ofMinutes(1), 8),
                bucket(5, 5, Duration.ofMinutes(1), 1, Duration.ofMinutes(15), Duration.ofMinutes(15)));
        Bucket4jLoginAttemptLimiter limiter = limiter(properties, clock);

        // Занимаем оба слота keyBudget: IP и аккаунт alice (у alice сразу активен backoff 15 мин).
        fail(limiter, "198.51.100.1", "alice");

        // Через 10 минут IP истёк по TTL и восстановил bucket, а alice ещё в backoff (15 мин).
        // Новый IP занимает освобождённый слот IP, но новый аккаунт bob не может вытеснить активную alice -> 503.
        clock.advance(Duration.ofMinutes(10));
        assertThatThrownBy(() -> limiter.acquire("198.51.100.2", "bob", UUID.randomUUID()))
                .isInstanceOf(ServiceUnavailableException.class);

        // Активное ограничение alice сохранилось.
        assertThatThrownBy(() -> limiter.acquire("198.51.100.3", "alice", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);

        // После завершения backoff (ещё +5 мин) и повторного простоя > keyTtl (+10 мин) оба слота освобождаются.
        clock.advance(Duration.ofMinutes(15));
        try (LoginAttemptLimiter.AttemptPermit permit =
                     limiter.acquire("198.51.100.4", "charlie", UUID.randomUUID())) {
            assertThat(permit).isNotNull();
        }
    }

    @Test
    @DisplayName("Ключ с активным AttemptPermit не удаляется по TTL до закрытия permit, и recordFailure включает backoff")
    void activePermitPreventsTtlCleanupUntilClosed() {
        MutableClock clock = new MutableClock(T0);
        LoginLimiterProperties properties = new LoginLimiterProperties(
                SECRET, "login-limit-v1", 2, Duration.ofMinutes(10), 64, Duration.ofMillis(50),
                bucket(10, 10, Duration.ofMinutes(1), 8),
                bucket(5, 5, Duration.ofMinutes(1), 1, Duration.ofSeconds(30), Duration.ofSeconds(60)));
        Bucket4jLoginAttemptLimiter limiter = limiter(properties, clock);

        try (LoginAttemptLimiter.AttemptPermit slowAttempt =
                     limiter.acquire("198.51.100.1", "alice", UUID.randomUUID())) {
            // Вход длится дольше keyTtl (10 мин), bucket уже полностью восстановился, но permit ещё активен.
            clock.advance(Duration.ofMinutes(11));

            // Попытка занять новые ключи запускает cleanup(), но ключи активного permit не вытесняются -> 503.
            assertThatThrownBy(() -> limiter.acquire("198.51.100.2", "bob", UUID.randomUUID()))
                    .isInstanceOf(ServiceUnavailableException.class);

            slowAttempt.recordFailure();
        }

        // recordFailure не потерян: backoff аккаунта alice включился.
        assertThatThrownBy(() -> limiter.acquire("198.51.100.1", "alice", UUID.randomUUID()))
                .isInstanceOfSatisfying(RateLimitedException.class,
                        ex -> assertThat(ex.retryAfterSeconds()).isEqualTo(30L));

        // После закрытия permit, истечения backoff и простоя >= keyTtl ключи успешно очищаются.
        clock.advance(Duration.ofMinutes(11));
        try (LoginAttemptLimiter.AttemptPermit permit =
                     limiter.acquire("198.51.100.2", "bob", UUID.randomUUID())) {
            assertThat(permit).isNotNull();
        }
    }

    @Test
    @DisplayName("Просроченный по TTL счётчик ошибок сбрасывается без запуска cleanup")
    void expiredTtlResetsStaleFailureCountWithoutCleanup() {
        MutableClock clock = new MutableClock(T0);
        Bucket4jLoginAttemptLimiter limiter = limiter(properties(), clock);

        fail(limiter, "198.51.100.1", "alice");
        fail(limiter, "198.51.100.2", "alice");

        // Прошло больше keyTtl (10 мин), bucket восстановлен, backoff отсутствует.
        clock.advance(Duration.ofMinutes(11));

        // Одиночная ошибка не должна сразу включать backoff третьего промаха.
        fail(limiter, "198.51.100.3", "alice");
        try (LoginAttemptLimiter.AttemptPermit permit =
                     limiter.acquire("198.51.100.4", "alice", UUID.randomUUID())) {
            assertThat(permit).isNotNull();
        }
    }

    @Test
    @DisplayName("Блокировка аккаунта не тратит токен IP и при backoff не расходует keyBudget")
    void accountBlockPreservesIpTokenAndKeyBudget() {
        MutableClock clock = new MutableClock(T0);
        LoginLimiterProperties properties = new LoginLimiterProperties(
                SECRET, "login-limit-v1", 4, Duration.ofMinutes(10), 64, Duration.ofMillis(50),
                bucket(1, 1, Duration.ofMinutes(1), 8),
                bucket(1, 1, Duration.ofMinutes(1), 3));
        Bucket4jLoginAttemptLimiter limiter = limiter(properties, clock);

        // Исчерпываем bucket аккаунта alice с первого IP (занято 2 из 4 слотов).
        try (LoginAttemptLimiter.AttemptPermit ignored =
                     limiter.acquire("198.51.100.1", "alice", UUID.randomUUID())) {
            assertThat(ignored).isNotNull();
        }
        // Второй IP (capacity=1) получает 429 по bucket аккаунта alice -> токен IP должен вернуться.
        assertThatThrownBy(() -> limiter.acquire("198.51.100.2", "alice", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);
        // Благодаря компенсации второй IP может войти в другой аккаунт bob (занимая 4-й слот).
        try (LoginAttemptLimiter.AttemptPermit permit =
                     limiter.acquire("198.51.100.2", "bob", UUID.randomUUID())) {
            assertThat(permit).isNotNull();
        }

        // Проверяем, что при активном ACCOUNT_BACKOFF новые IP не тратят оставшийся keyBudget (0 свободных слотов).
        clock.advance(Duration.ofMinutes(1));
        fail(limiter, "198.51.100.1", "alice");
        clock.advance(Duration.ofMinutes(1));
        fail(limiter, "198.51.100.1", "alice");
        clock.advance(Duration.ofMinutes(1));
        fail(limiter, "198.51.100.1", "alice");

        assertThatThrownBy(() -> limiter.acquire("198.51.100.99", "alice", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);
    }

    @Test
    @DisplayName("Параллельные запросы одного ключа на границе maxKeys не переводят прогон в ERROR")
    void concurrentRequestsOnMaxKeysBoundaryDoNotFalselyFailRun() throws Exception {
        MutableClock clock = new MutableClock(T0);
        BusinessClock businessClock = new BusinessClock(clock);
        RuntimeStateManager manager = new RuntimeStateManager(
                () -> ShopMode.PROTECTED,
                new RuntimeProperties("", false, Duration.ofSeconds(5)),
                businessClock);
        LoginLimiterProperties properties = new LoginLimiterProperties(
                SECRET, "login-limit-v1", 2, Duration.ofMinutes(10), 16, Duration.ofSeconds(1),
                bucket(10, 10, Duration.ofMinutes(1), 20),
                bucket(10, 10, Duration.ofMinutes(1), 20));
        Bucket4jLoginAttemptLimiter limiter = new Bucket4jLoginAttemptLimiter(properties, manager, clock);
        manager.addRunLifecycleListener(limiter);

        UUID runId = UUID.randomUUID();
        manager.prepare(runId, new RuntimeStateManager.RunContext(
                ShopMode.PROTECTED, clock.instant(), clock.instant().plusSeconds(3600)));
        manager.open(runId);

        int threads = 8;
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch inFlight = new CountDownLatch(threads);
        CountDownLatch releaseSlowAuth = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(threads);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await();
                    try (LoginAttemptLimiter.AttemptPermit permit =
                                 limiter.acquire("198.51.100.10", "shared_user", UUID.randomUUID())) {
                        // Имитируем параллельный BCrypt: ключ не удерживается, все потоки доходят до этой точки.
                        inFlight.countDown();
                        assertThat(releaseSlowAuth.await(2, TimeUnit.SECONDS)).isTrue();
                        permit.recordSuccess();
                    }
                    return null;
                }));
            }
            startGate.countDown();
            assertThat(inFlight.await(2, TimeUnit.SECONDS)).isTrue();
            releaseSlowAuth.countDown();
            for (Future<?> future : futures) {
                future.get(2, TimeUnit.SECONDS);
            }
        }

        assertThat(manager.getStatus(runId).state()).isEqualTo(RuntimeStateManager.State.OPEN);
    }

    @Test
    @DisplayName("DecisionLog фиксирует ALLOW/BLOCK для shop.login-limiter без утечки логина и секрета")
    void decisionLogRecordsDecisionsWithoutSecrets() {
        Logger decisionLogger = (Logger) LoggerFactory.getLogger("lab.decision");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        decisionLogger.addAppender(appender);
        try {
            MutableClock clock = new MutableClock(T0);
            Bucket4jLoginAttemptLimiter limiter = limiter(properties(4), clock);
            String login = "secret_login_42";

            UUID allowId = UUID.randomUUID();
            try (LoginAttemptLimiter.AttemptPermit permit = limiter.acquire("198.51.100.1", login, allowId)) {
                permit.recordFailure();
            }
            fail(limiter, "198.51.100.2", login);
            fail(limiter, "198.51.100.3", login);

            UUID blockId = UUID.randomUUID();
            assertThatThrownBy(() -> limiter.acquire("198.51.100.4", login, blockId))
                    .isInstanceOf(RateLimitedException.class);

            JsonMapper json = new JsonMapper();
            List<JsonNode> entries = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .map(json::readTree)
                    .toList();

            assertThat(entries).anySatisfy(entry -> {
                assertThat(entry.get("requestId").asString()).isEqualTo(allowId.toString());
                assertThat(entry.get("policyId").asString()).isEqualTo("shop.login-limiter");
                assertThat(entry.get("kind").asString()).isEqualTo("SECURITY");
                assertThat(entry.get("decision").asString()).isEqualTo("ALLOW");
                assertThat(entry.get("reason").asString()).isEqualTo("WITHIN_LIMIT");
            });
            assertThat(entries).anySatisfy(entry -> {
                assertThat(entry.get("requestId").asString()).isEqualTo(blockId.toString());
                assertThat(entry.get("policyId").asString()).isEqualTo("shop.login-limiter");
                assertThat(entry.get("kind").asString()).isEqualTo("SECURITY");
                assertThat(entry.get("decision").asString()).isEqualTo("BLOCK");
                assertThat(entry.get("reason").asString()).isEqualTo("ACCOUNT_BACKOFF");
            });
            assertThat(appender.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(line -> line.contains(login) || line.contains(SECRET));
        } finally {
            decisionLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("В Spring-контексте protected лимитер регистрируется в RuntimeStateManager и сбрасывается при prepare")
    void springContextWiresLimiterLifecycleByProfile() {
        ApplicationContextRunner protectedRunner = new ApplicationContextRunner()
                .withUserConfiguration(LoginLimiterConfiguration.class, Bucket4jLoginAttemptLimiter.class,
                        NoOpLoginAttemptLimiter.class, RuntimeStateManager.class, BusinessClock.class)
                .withBean(ShopImplementation.class, () -> () -> ShopMode.PROTECTED)
                .withBean(RuntimeProperties.class, () -> new RuntimeProperties("", false, Duration.ofSeconds(1)))
                .withBean(Clock.class, () -> Clock.fixed(T0, ZoneOffset.UTC))
                .withPropertyValues(
                        "spring.profiles.active=protected",
                        "app.login-limiter.hmac-secret=" + SECRET,
                        "app.login-limiter.policy-version=login-limit-v1",
                        "app.login-limiter.max-keys=100",
                        "app.login-limiter.key-ttl=10m",
                        "app.login-limiter.max-pending-requests=16",
                        "app.login-limiter.pending-acquire-timeout=50ms",
                        "app.login-limiter.ip.capacity=10",
                        "app.login-limiter.ip.refill-tokens=10",
                        "app.login-limiter.ip.refill-period=1m",
                        "app.login-limiter.ip.backoff-failure-threshold=8",
                        "app.login-limiter.ip.backoff-initial-delay=2s",
                        "app.login-limiter.ip.backoff-max-delay=60s",
                        "app.login-limiter.account.capacity=5",
                        "app.login-limiter.account.refill-tokens=5",
                        "app.login-limiter.account.refill-period=1m",
                        "app.login-limiter.account.backoff-failure-threshold=3",
                        "app.login-limiter.account.backoff-initial-delay=2s",
                        "app.login-limiter.account.backoff-max-delay=60s");

        protectedRunner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(Bucket4jLoginAttemptLimiter.class);
            assertThat(context).doesNotHaveBean(NoOpLoginAttemptLimiter.class);

            Bucket4jLoginAttemptLimiter limiter = context.getBean(Bucket4jLoginAttemptLimiter.class);
            RuntimeStateManager manager = context.getBean(RuntimeStateManager.class);
            RuntimeStateManager.RunContext runContext = new RuntimeStateManager.RunContext(
                    ShopMode.PROTECTED, T0, T0.plusSeconds(3600));

            UUID run1 = UUID.randomUUID();
            manager.prepare(run1, runContext);
            fail(limiter, "198.51.100.1", "alice");
            fail(limiter, "198.51.100.2", "alice");
            fail(limiter, "198.51.100.3", "alice");
            assertThatThrownBy(() -> limiter.acquire("198.51.100.4", "alice", UUID.randomUUID()))
                    .isInstanceOf(RateLimitedException.class);
            manager.close(run1);

            UUID run2 = UUID.randomUUID();
            manager.prepare(run2, runContext);
            try (LoginAttemptLimiter.AttemptPermit permit =
                         limiter.acquire("198.51.100.4", "alice", UUID.randomUUID())) {
                assertThat(permit).isNotNull();
            }
        });

        new ApplicationContextRunner()
                .withUserConfiguration(LoginLimiterConfiguration.class, Bucket4jLoginAttemptLimiter.class,
                        NoOpLoginAttemptLimiter.class)
                .withPropertyValues("spring.profiles.active=vulnerable")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(NoOpLoginAttemptLimiter.class);
                    assertThat(context).doesNotHaveBean(Bucket4jLoginAttemptLimiter.class);
                });
    }

    private static void fail(Bucket4jLoginAttemptLimiter limiter, String clientIp, String login) {
        try (LoginAttemptLimiter.AttemptPermit permit = limiter.acquire(clientIp, login, UUID.randomUUID())) {
            permit.recordFailure();
        }
    }

    private static void success(Bucket4jLoginAttemptLimiter limiter, String clientIp, String login) {
        try (LoginAttemptLimiter.AttemptPermit permit = limiter.acquire(clientIp, login, UUID.randomUUID())) {
            permit.recordSuccess();
        }
    }

    private static void assertBackoff(Bucket4jLoginAttemptLimiter limiter, long seconds) {
        assertThatThrownBy(() -> limiter.acquire("198.51.100.250", "alice", UUID.randomUUID()))
                .isInstanceOfSatisfying(RateLimitedException.class,
                        ex -> assertThat(ex.retryAfterSeconds()).isEqualTo(seconds));
    }

    private static Bucket4jLoginAttemptLimiter limiter(LoginLimiterProperties properties, MutableClock clock) {
        BusinessClock businessClock = new BusinessClock(clock);
        RuntimeStateManager manager = new RuntimeStateManager(
                () -> ShopMode.PROTECTED,
                new RuntimeProperties("", false, Duration.ofSeconds(5)),
                businessClock);
        return new Bucket4jLoginAttemptLimiter(properties, manager, clock);
    }

    private static LoginLimiterProperties properties() {
        return properties(10_000);
    }

    private static LoginLimiterProperties properties(int maxKeys) {
        return new LoginLimiterProperties(
                SECRET, "login-limit-v1", maxKeys, Duration.ofMinutes(10),
                64, Duration.ofMillis(50),
                bucket(10, 10, Duration.ofMinutes(1), 8),
                bucket(5, 5, Duration.ofMinutes(1), 3));
    }

    private static LoginLimiterProperties.BucketPolicy bucket(long capacity,
                                                              long refillTokens,
                                                              Duration refillPeriod,
                                                              int threshold) {
        return bucket(capacity, refillTokens, refillPeriod, threshold, Duration.ofSeconds(2), Duration.ofSeconds(60));
    }

    private static LoginLimiterProperties.BucketPolicy bucket(long capacity,
                                                              long refillTokens,
                                                              Duration refillPeriod,
                                                              int threshold,
                                                              Duration initialDelay,
                                                              Duration maxDelay) {
        return new LoginLimiterProperties.BucketPolicy(
                capacity, refillTokens, refillPeriod, threshold, initialDelay, maxDelay);
    }
}
