package lab.shop.application.service;

import java.util.UUID;

/**
 * Ограничитель попыток входа. В protected Shop реализуется Bucket4j, в vulnerable - no-op.
 */
public interface LoginAttemptLimiter {

    AttemptPermit acquire(String clientIp, String normalizedLogin, UUID requestId);

    interface AttemptPermit extends AutoCloseable {

        void recordSuccess();

        void recordFailure();

        @Override
        default void close() {
        }
    }
}
