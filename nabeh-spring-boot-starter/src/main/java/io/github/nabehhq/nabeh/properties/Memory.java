package io.github.nabehhq.nabeh.properties;

import java.time.Duration;

/**
 * Configuration for conversation memory.
 */
public class Memory {
    private boolean enabled = true;
    private NabehStoreType store = NabehStoreType.MEMORY;
    private int maxTurns = 5;
    private Duration expireAfter = Duration.ofHours(2);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public NabehStoreType getStore() {
        return store;
    }

    public void setStore(NabehStoreType store) {
        this.store = store != null ? store : NabehStoreType.MEMORY;
    }

    public int getMaxTurns() {
        return maxTurns;
    }

    public void setMaxTurns(int maxTurns) {
        this.maxTurns = maxTurns;
    }

    public Duration getExpireAfter() {
        return expireAfter;
    }

    public void setExpireAfter(Duration expireAfter) {
        this.expireAfter = expireAfter;
    }
}
