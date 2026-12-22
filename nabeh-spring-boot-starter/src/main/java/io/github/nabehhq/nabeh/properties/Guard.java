package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for guard settings including DML intent detection.
 */
public class Guard {
    private boolean dmlIntentCheckEnabled = true;

    public boolean isDmlIntentCheckEnabled() {
        return dmlIntentCheckEnabled;
    }

    public void setDmlIntentCheckEnabled(boolean dmlIntentCheckEnabled) {
        this.dmlIntentCheckEnabled = dmlIntentCheckEnabled;
    }
}
