package lab.shop.secured.service;

import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.TimeMeter;
import io.github.bucket4j.local.SynchronizationStrategy;
import jakarta.annotation.PostConstruct;
import lab.shop.api.exception.RateLimitedException;
import lab.shop.api.exception.ServiceUnavailableException;
import lab.shop.application.service.LoginAttemptLimiter;
import lab.shop.logging.DecisionLog;
import lab.shop.logging.DecisionLog.Decision;
import lab.shop.logging.DecisionLog.Kind;
import lab.shop.runtime.RunLifecycleListener;
import lab.shop.runtime.RuntimeStateManager;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-memory Bucket4j limiter для POST /auth/login в protected Shop.
 * <br>
 * Ключи IP и HMAC(normalizedLogin) независимы. Бюджет расходуется до BCrypt;
 * результат BCrypt обновляет backoff. Блокировки ключей не удерживают BCrypt и БД.
 */
@Service
@Profile("protected")
public class Bucket4jLoginAttemptLimiter implements LoginAttemptLimiter, RunLifecycleListener {

    private static final String POLICY_ID = "shop.login-limiter";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private final LoginLimiterProperties properties;
    private final RuntimeStateManager runtimeStateManager;
    private final Clock clock;
    private final SecretKeySpec hmacKey;
    private final TimeMeter timeMeter;
    private final Object cleanupLock = new Object();
    private final AtomicReference<RunState> currentState = new AtomicReference<>();

    public Bucket4jLoginAttemptLimiter(LoginLimiterProperties properties,
                                       RuntimeStateManager runtimeStateManager,
                                       Clock clock) {
        this.properties = properties;
        this.runtimeStateManager = runtimeStateManager;
        this.clock = clock;
        this.hmacKey = new SecretKeySpec(properties.hmacSecret().getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
        this.currentState.set(new RunState(properties, null));
        this.timeMeter = new TimeMeter() {
            @Override
            public long currentTimeNanos() {
                Instant now = clock.instant();
                return now.getEpochSecond() * NANOS_PER_SECOND + now.getNano();
            }

            @Override
            public boolean isWallClockBased() {
                return false;
            }
        };
    }

    @PostConstruct
    void registerRunLifecycleListener() {
        runtimeStateManager.addRunLifecycleListener(this);
    }

    @Override
    public AttemptPermit acquire(String clientIp, String normalizedLogin, UUID requestId) {
        RunState runState = currentState.get();
        LimiterKey ipKey = new LimiterKey(KindKey.IP, canonicalIp(clientIp));
        LimiterKey accountKey = new LimiterKey(KindKey.ACCOUNT, accountKey(normalizedLogin));

        acquireInFlightSlot(runState, requestId);

        Entry ipEntry = null;
        Entry accountEntry = null;
        boolean handedOff = false;
        try {
            // Сначала проверяем активный backoff уже существующих ключей, чтобы не тратить keyBudget
            // и не создавать лишние записи при атаке на заблокированный IP или аккаунт.
            AttemptResult existingIpBackoff = checkExistingBackoff(runState, ipKey);
            if (!existingIpBackoff.allowed()) {
                handleBlocked(requestId, runState, existingIpBackoff);
            }
            AttemptResult existingAccountBackoff = checkExistingBackoff(runState, accountKey);
            if (!existingAccountBackoff.allowed()) {
                handleBlocked(requestId, runState, existingAccountBackoff);
            }

            AttemptResult ip = attempt(runState, ipKey, properties.ip());
            if (!ip.allowed()) {
                handleBlocked(requestId, runState, ip);
            }
            ipEntry = ip.entry();

            AttemptResult account = attempt(runState, accountKey, properties.account());
            if (!account.allowed()) {
                compensate(runState, ipKey);
                handleBlocked(requestId, runState, account);
            }
            accountEntry = account.entry();

            DecisionLog.record(requestId.toString(), POLICY_ID, Kind.SECURITY, Decision.ALLOW, "WITHIN_LIMIT");
            handedOff = true;
            return new Permit(runState, ipKey, ipEntry, accountKey, accountEntry);
        } finally {
            if (!handedOff) {
                releaseActivePermit(ipEntry);
                releaseActivePermit(accountEntry);
                runState.inFlight.release();
            }
        }
    }

    @Override
    public void onRunPrepared(UUID runId) {
        currentState.set(new RunState(properties, runId));
    }

    private void acquireInFlightSlot(RunState runState, UUID requestId) {
        try {
            if (runState.inFlight.tryAcquire(properties.pendingAcquireTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
                return;
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
        DecisionLog.record(requestId.toString(), POLICY_ID, Kind.TECHNICAL, Decision.BLOCK, "IN_FLIGHT_LIMIT_EXCEEDED");
        throw new RateLimitedException(1L);
    }

    private AttemptResult checkExistingBackoff(RunState runState, LimiterKey key) {
        Entry entry = runState.entries.get(key);
        if (entry == null) {
            return AttemptResult.allow();
        }
        synchronized (entry) {
            if (runState.entries.get(key) != entry) {
                return AttemptResult.allow();
            }
            Instant now = clock.instant();
            if (isInactive(entry, now)) {
                entry.failureCount = 0;
                entry.backoffUntil = null;
                return AttemptResult.allow();
            }
            if (entry.backoffUntil != null && entry.backoffUntil.isAfter(now)) {
                entry.lastActivityAt = now;
                return AttemptResult.blocked(prefix(key) + "BACKOFF", secondsUntil(now, entry.backoffUntil));
            }
            return AttemptResult.allow();
        }
    }

    private AttemptResult attempt(RunState runState, LimiterKey key, LoginLimiterProperties.BucketPolicy policy) {
        while (true) {
            Entry entry = entry(runState, key, policy);
            if (entry == null) {
                return AttemptResult.keyBudgetExhausted();
            }
            synchronized (entry) {
                if (runState.entries.get(key) != entry) {
                    continue;
                }
                Instant now = clock.instant();
                if (isInactive(entry, now)) {
                    entry.failureCount = 0;
                    entry.backoffUntil = null;
                }
                entry.lastActivityAt = now;
                if (entry.backoffUntil != null && entry.backoffUntil.isAfter(now)) {
                    return AttemptResult.blocked(prefix(key) + "BACKOFF", secondsUntil(now, entry.backoffUntil));
                }
                ConsumptionProbe probe = entry.bucket.tryConsumeAndReturnRemaining(1);
                if (!probe.isConsumed()) {
                    return AttemptResult.blocked(prefix(key) + "RATE_LIMITED",
                            nanosToSeconds(probe.getNanosToWaitForRefill()));
                }
                ++entry.activePermits;
                return AttemptResult.allow(entry);
            }
        }
    }

    private @Nullable Entry entry(RunState runState, LimiterKey key, LoginLimiterProperties.BucketPolicy policy) {
        Entry existing = runState.entries.get(key);
        if (existing != null) {
            return existing;
        }
        Entry created = tryCreateEntry(runState, key, policy);
        if (created != null) {
            return created;
        }
        cleanup(runState);
        return tryCreateEntry(runState, key, policy);
    }

    private @Nullable Entry tryCreateEntry(RunState runState,
                                           LimiterKey key,
                                           LoginLimiterProperties.BucketPolicy policy) {
        return runState.entries.compute(key, (_, existing) -> {
            if (existing != null) {
                return existing;
            }
            if (!runState.keyBudget.tryAcquire()) {
                return null;
            }
            return new Entry(policy, bucket(policy), clock.instant());
        });
    }

    private void handleBlocked(UUID requestId, RunState runState, AttemptResult result) {
        String reason = result.reason();
        if (result.serviceUnavailable()) {
            DecisionLog.record(requestId.toString(), POLICY_ID, Kind.TECHNICAL, Decision.BLOCK, reason);
            UUID runId = runState.runId();
            if (runId != null) {
                runtimeStateManager.onLogError(runId, "Исчерпан бюджет ключей ограничителя входа");
            }
            throw new ServiceUnavailableException("Исчерпан бюджет ключей ограничителя входа");
        }
        DecisionLog.record(requestId.toString(), POLICY_ID, Kind.SECURITY, Decision.BLOCK, reason);
        throw new RateLimitedException(result.retryAfterSeconds());
    }

    private void compensate(RunState runState, LimiterKey key) {
        Entry entry = runState.entries.get(key);
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            if (runState.entries.get(key) == entry) {
                entry.bucket.addTokens(1);
            }
        }
    }

    private void cleanup(RunState runState) {
        synchronized (cleanupLock) {
            Instant now = clock.instant();
            for (Map.Entry<LimiterKey, Entry> mapEntry : runState.entries.entrySet()) {
                Entry entry = mapEntry.getValue();
                synchronized (entry) {
                    if (runState.entries.get(mapEntry.getKey()) != entry) {
                        continue;
                    }
                    if (isInactive(entry, now)) {
                        if (runState.entries.remove(mapEntry.getKey(), entry)) {
                            runState.keyBudget.release();
                        }
                    }
                }
            }
        }
    }

    private boolean isInactive(Entry entry, Instant now) {
        return entry.activePermits == 0
                && !entry.lastActivityAt.plus(properties.keyTtl()).isAfter(now)
                && (entry.backoffUntil == null || !entry.backoffUntil.isAfter(now))
                && entry.bucket.getAvailableTokens() >= entry.policy.capacity();
    }

    private static void releaseActivePermit(@Nullable Entry entry) {
        if (entry != null) {
            entry.releaseActivePermit();
        }
    }

    private Bucket bucket(LoginLimiterProperties.BucketPolicy policy) {
        return Bucket.builder()
                .withCustomTimePrecision(timeMeter)
                .withSynchronizationStrategy(SynchronizationStrategy.NONE)
                .addLimit(limit -> limit.capacity(policy.capacity())
                        .refillGreedy(policy.refillTokens(), policy.refillPeriod()))
                .build();
    }

    private String accountKey(String normalizedLogin) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(hmacKey);
            byte[] digest = mac.doFinal(
                    (properties.policyVersion() + "\0" + normalizedLogin).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Не удалось вычислить HMAC ключа аккаунта", ex);
        }
    }

    private static String canonicalIp(String clientIp) {
        try {
            return InetAddress.ofLiteral(clientIp).getHostAddress();
        } catch (IllegalArgumentException _) {
            return clientIp;
        }
    }

    private static String prefix(LimiterKey key) {
        return key.kind() == KindKey.IP ? "IP_" : "ACCOUNT_";
    }

    private static long secondsUntil(Instant now, Instant until) {
        return nanosToSeconds(Math.max(0L, Duration.between(now, until).toNanos()));
    }

    private static long nanosToSeconds(long nanos) {
        return Math.max(1L, (nanos + NANOS_PER_SECOND - 1L) / NANOS_PER_SECOND);
    }

    private static Duration backoffDelay(LoginLimiterProperties.BucketPolicy policy, int exponent) {
        Duration delay = policy.backoffInitialDelay();
        Duration max = policy.backoffMaxDelay();
        for (int i = 0; i < exponent && delay.compareTo(max) < 0; i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(max) > 0 ? max : delay;
    }

    private enum KindKey {
        IP,
        ACCOUNT
    }

    private record LimiterKey(KindKey kind, String value) {
    }

    private static final class RunState {

        private final @Nullable UUID runId;
        private final ConcurrentHashMap<LimiterKey, Entry> entries = new ConcurrentHashMap<>();
        private final Semaphore keyBudget;
        private final Semaphore inFlight;

        private RunState(LoginLimiterProperties properties, @Nullable UUID runId) {
            this.runId = runId;
            this.keyBudget = new Semaphore(properties.maxKeys());
            this.inFlight = new Semaphore(properties.maxPendingRequests());
        }

        private @Nullable UUID runId() {
            return runId;
        }
    }

    private static final class Entry {

        private final LoginLimiterProperties.BucketPolicy policy;
        private final Bucket bucket;
        private int activePermits;
        private int failureCount;
        private @Nullable Instant backoffUntil;
        private Instant lastActivityAt;

        private Entry(LoginLimiterProperties.BucketPolicy policy, Bucket bucket, Instant lastActivityAt) {
            this.policy = policy;
            this.bucket = bucket;
            this.lastActivityAt = lastActivityAt;
        }

        private synchronized void releaseActivePermit() {
            if (activePermits > 0) {
                activePermits--;
            }
        }
    }

    private record AttemptResult(boolean allowed,
                                 boolean serviceUnavailable,
                                 @Nullable String reason,
                                 long retryAfterSeconds,
                                 @Nullable Entry entry) {

        private static AttemptResult allow() {
            return new AttemptResult(true, false, null, 0L, null);
        }

        private static AttemptResult allow(Entry entry) {
            return new AttemptResult(true, false, null, 0L, entry);
        }

        private static AttemptResult blocked(String reason, long retryAfterSeconds) {
            return new AttemptResult(false, false, reason, retryAfterSeconds, null);
        }

        private static AttemptResult keyBudgetExhausted() {
            return new AttemptResult(false, true, "KEY_BUDGET_EXHAUSTED", 0L, null);
        }
    }

    private final class Permit implements AttemptPermit {

        private final RunState runState;
        private final LimiterKey ipKey;
        private final Entry ipEntry;
        private final LimiterKey accountKey;
        private final Entry accountEntry;
        private boolean recorded;
        private boolean closed;

        private Permit(RunState runState, LimiterKey ipKey, Entry ipEntry, LimiterKey accountKey, Entry accountEntry) {
            this.runState = runState;
            this.ipKey = ipKey;
            this.ipEntry = ipEntry;
            this.accountKey = accountKey;
            this.accountEntry = accountEntry;
        }

        @Override
        public void recordSuccess() {
            if (recorded || closed || runState != currentState.get()) {
                return;
            }
            recorded = true;
            update(runState, accountKey, properties.account(), false);
        }

        @Override
        public void recordFailure() {
            if (recorded || closed || runState != currentState.get()) {
                return;
            }
            recorded = true;
            update(runState, ipKey, properties.ip(), true);
            update(runState, accountKey, properties.account(), true);
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            releaseActivePermit(ipEntry);
            releaseActivePermit(accountEntry);
            runState.inFlight.release();
        }
    }

    private void update(RunState runState, LimiterKey key,
                        LoginLimiterProperties.BucketPolicy policy, boolean failure) {
        Entry entry = runState.entries.get(key);
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            if (runState.entries.get(key) != entry) {
                return;
            }
            Instant now = clock.instant();
            entry.lastActivityAt = now;
            if (failure) {
                entry.failureCount++;
                if (entry.failureCount >= policy.backoffFailureThreshold()) {
                    int exponent = entry.failureCount - policy.backoffFailureThreshold();
                    entry.backoffUntil = now.plus(backoffDelay(policy, exponent));
                }
            } else {
                entry.failureCount = 0;
                entry.backoffUntil = null;
            }
        }
    }
}
