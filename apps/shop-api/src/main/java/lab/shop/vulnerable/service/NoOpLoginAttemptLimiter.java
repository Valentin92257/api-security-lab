package lab.shop.vulnerable.service;

import lab.shop.application.service.LoginAttemptLimiter;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Vulnerable Shop не ведёт счётчики и не ограничивает вход.
 */
@Service
@Profile("vulnerable")
public class NoOpLoginAttemptLimiter implements LoginAttemptLimiter {

    private static final AttemptPermit PERMIT = new AttemptPermit() {
        @Override
        public void recordSuccess() {
        }

        @Override
        public void recordFailure() {
        }
    };

    @Override
    public AttemptPermit acquire(String clientIp, String normalizedLogin, UUID requestId) {
        return PERMIT;
    }
}
