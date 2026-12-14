package lab.shop.api.security;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Тестовая конфигурация: подменяет системные часы на управляемые, чтобы проверять backoff и refill без ожидания.
 */
@TestConfiguration(proxyBeanMethods = false)
public class AdjustableLimiterClockConfig {

    @Bean
    @Primary
    public MutableClock adjustableLimiterClock() {
        return new MutableClock(Instant.parse("2026-01-01T10:00:00Z"));
    }

    public static final class MutableClock extends Clock {

        private final AtomicReference<Instant> instant;

        public MutableClock(Instant instant) {
            this.instant = new AtomicReference<>(instant);
        }

        public void advance(Duration duration) {
            instant.updateAndGet(current -> current.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant.get();
        }
    }
}
