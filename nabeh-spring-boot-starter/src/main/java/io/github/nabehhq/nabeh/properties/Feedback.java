package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for user feedback collection.
 */
public class Feedback {
    private boolean enabled = true;
    private NabehStoreType store = NabehStoreType.MEMORY;
    private int maxEntries = 1000;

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

    public int getMaxEntries() {
        return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
        this.maxEntries = maxEntries;
    }
}
