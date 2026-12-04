package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for the Nabeh web endpoint.
 */
public class Web {
    private boolean enabled = true;
    private String path = "/nabeh";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }
}
