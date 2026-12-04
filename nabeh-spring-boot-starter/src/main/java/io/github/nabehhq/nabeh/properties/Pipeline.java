package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for the pipeline execution mode.
 */
public class Pipeline {
    private boolean fastMode = true;

    public boolean isFastMode() {
        return fastMode;
    }

    public void setFastMode(boolean fastMode) {
        this.fastMode = fastMode;
    }
}
