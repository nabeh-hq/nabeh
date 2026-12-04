package io.github.nabehhq.nabeh.properties;

import java.time.Duration;

/**
 * Configuration for audit logging.
 */
public class Audit {
    private boolean enabled = true;
    private String store = "auto";
    private Duration retention = Duration.ofDays(90);
    private Duration sweepInterval = Duration.ofHours(1);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getStore() {
        return store;
    }

    public void setStore(String store) {
        this.store = store == null || store.isBlank() ? "auto" : store.trim();
    }

    public Duration getRetention() {
        return retention;
    }

    public void setRetention(Duration retention) {
        this.retention = retention;
    }

    public Duration getSweepInterval() {
        return sweepInterval;
    }

    public void setSweepInterval(Duration sweepInterval) {
        this.sweepInterval = sweepInterval;
    }
}
