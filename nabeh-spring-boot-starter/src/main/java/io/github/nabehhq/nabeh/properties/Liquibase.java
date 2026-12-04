package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for Liquibase integration.
 */
public class Liquibase {
    /**
     * Enable Liquibase for Nabeh's own schema tables. Default {@code false} prevents conflicts when the user has their
     * own migration tool.
     */
    private boolean enabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
