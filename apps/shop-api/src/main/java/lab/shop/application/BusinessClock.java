package lab.shop.application;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Бизнес-часы магазина (корзина, заказы, срок действия купонов).
 * JWT и access-логи используют реальный {@link Clock}; база бизнес-часов задаётся через Runtime API.
 */
@Component
@RequiredArgsConstructor
public class BusinessClock {

    private final Clock clock;
    private final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);

    public Instant now() {
        return clock.instant().plus(offset.get());
    }

    public void setBase(Instant businessTimeBase) {
        Objects.requireNonNull(businessTimeBase, "businessTimeBase не может быть null");
        offset.set(Duration.between(clock.instant(), businessTimeBase));
    }

    public void reset() {
        offset.set(Duration.ZERO);
    }
}
