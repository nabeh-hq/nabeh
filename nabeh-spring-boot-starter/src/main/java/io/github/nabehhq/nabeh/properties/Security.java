package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for security settings.
 */
public class Security {
    private boolean allowAnonymous = false;

    public boolean isAllowAnonymous() {
        return allowAnonymous;
    }

    public void setAllowAnonymous(boolean allowAnonymous) {
        this.allowAnonymous = allowAnonymous;
    }
}
