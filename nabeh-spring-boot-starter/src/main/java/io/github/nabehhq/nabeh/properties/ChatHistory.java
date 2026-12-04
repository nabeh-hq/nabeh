package io.github.nabehhq.nabeh.properties;

import java.time.Duration;

/**
 * Sidebar transcripts. Off in the starter so an embedded app does not store questions until it opts in.
 * {@code nabeh-server} turns it on.
 */
public class ChatHistory {
    private boolean enabled = false;
    private String store = "auto";
    private Duration retention = Duration.ZERO;
    private Duration sweepInterval = Duration.ofHours(1);
    private int previewRows = 20;
    private int previewBytes = 32768;
    private final Title title = new Title();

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
        this.retention = retention == null ? Duration.ZERO : retention;
    }

    public Duration getSweepInterval() {
        return sweepInterval;
    }

    public void setSweepInterval(Duration sweepInterval) {
        this.sweepInterval = sweepInterval;
    }

    public int getPreviewRows() {
        return previewRows;
    }

    public void setPreviewRows(int previewRows) {
        this.previewRows = Math.min(100, Math.max(1, previewRows));
    }

    public int getPreviewBytes() {
        return previewBytes;
    }

    public void setPreviewBytes(int previewBytes) {
        this.previewBytes = Math.max(1, previewBytes);
    }

    public Title getTitle() {
        return title;
    }

    /**
     * Chat history title generation configuration.
     */
    public static class Title {
        private boolean enabled = true;
        private Duration timeout = Duration.ofSeconds(8);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout == null ? Duration.ofSeconds(8) : timeout;
        }
    }
}
