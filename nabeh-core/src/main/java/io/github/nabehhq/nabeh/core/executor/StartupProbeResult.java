package io.github.nabehhq.nabeh.core.executor;

import org.jspecify.annotations.Nullable;

/**
 * Diagnostic outcome of database connectivity and privilege probes performed at startup.
 */
public record StartupProbeResult(boolean connected, boolean readOnlyEnforced, boolean writableDetected,
        @Nullable String warning, boolean privilegeUnknown) {
    public StartupProbeResult(boolean connected, boolean readOnlyEnforced, boolean writableDetected,
            @Nullable String warning) {
        this(connected, readOnlyEnforced, writableDetected, warning, false);
    }
}
