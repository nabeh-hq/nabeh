package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for answer generation.
 */
public class Answer {
    private boolean enabled = true;
    private int maxChars = 600;
    private boolean fastScalar = true;
    private int sampleRows = 3;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxChars() {
        return maxChars;
    }

    public void setMaxChars(int maxChars) {
        this.maxChars = maxChars;
    }

    public boolean isFastScalar() {
        return fastScalar;
    }

    public void setFastScalar(boolean fastScalar) {
        this.fastScalar = fastScalar;
    }

    public int getSampleRows() {
        return sampleRows;
    }

    public void setSampleRows(int sampleRows) {
        this.sampleRows = sampleRows;
    }
}
