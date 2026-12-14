package lab.shop.runtime;

import java.util.UUID;

/**
 * Уведомление о создании нового прогона. Вызывается из {@link RuntimeStateManager#prepare}
 * только при первом prepare, до открытия admission.
 */
@FunctionalInterface
public interface RunLifecycleListener {

    void onRunPrepared(UUID runId);
}
