package io.github.nabehhq.nabeh.properties;

import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.continuation.ContinuationLexicon;

/**
 * Conversational continuation and deterministic result pagination settings.
 */
public class Continuation {

    private boolean enabled = true;
    private String store = "auto";
    private String lexicon = ContinuationLexicon.DEFAULT_LOCATION;
    private List<String> extraPhrases = List.of();
    private int maxOffset = 10_000;
    private int maxEntries = 2_000;
    private @Nullable Duration ttl;
    private Duration sweepInterval = Duration.ofHours(1);
    private boolean stabilizeOrder = true;
    private boolean synthesizeAnswer = false;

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

    public String getLexicon() {
        return lexicon;
    }

    public void setLexicon(String lexicon) {
        this.lexicon = lexicon == null || lexicon.isBlank() ? ContinuationLexicon.DEFAULT_LOCATION : lexicon.trim();
    }

    public List<String> getExtraPhrases() {
        return extraPhrases;
    }

    public void setExtraPhrases(List<String> extraPhrases) {
        this.extraPhrases = extraPhrases == null ? List.of() : List.copyOf(extraPhrases);
    }

    public int getMaxOffset() {
        return maxOffset;
    }

    public void setMaxOffset(int maxOffset) {
        this.maxOffset = Math.max(0, maxOffset);
    }

    public int getMaxEntries() {
        return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
    }

    public @Nullable Duration getTtl() {
        return ttl;
    }

    public void setTtl(@Nullable Duration ttl) {
        this.ttl = ttl;
    }

    public Duration getSweepInterval() {
        return sweepInterval;
    }

    public void setSweepInterval(Duration sweepInterval) {
        this.sweepInterval = sweepInterval == null ? Duration.ofHours(1) : sweepInterval;
    }

    public boolean isStabilizeOrder() {
        return stabilizeOrder;
    }

    public void setStabilizeOrder(boolean stabilizeOrder) {
        this.stabilizeOrder = stabilizeOrder;
    }

    public boolean isSynthesizeAnswer() {
        return synthesizeAnswer;
    }

    public void setSynthesizeAnswer(boolean synthesizeAnswer) {
        this.synthesizeAnswer = synthesizeAnswer;
    }
}
