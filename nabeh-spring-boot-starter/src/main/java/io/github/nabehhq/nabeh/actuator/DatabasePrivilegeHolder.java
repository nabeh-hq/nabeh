package io.github.nabehhq.nabeh.actuator;

import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.executor.StartupProbeResult;

/**
 * Holds the result of the one-time startup privilege probe for Actuator health checks.
 */
public class DatabasePrivilegeHolder {

    private final AtomicReference<@Nullable StartupProbeResult> privilegeResult = new AtomicReference<>();

    public void set(@Nullable StartupProbeResult result) {
        this.privilegeResult.set(result);
    }

    public @Nullable StartupProbeResult get() {
        return this.privilegeResult.get();
    }
}
