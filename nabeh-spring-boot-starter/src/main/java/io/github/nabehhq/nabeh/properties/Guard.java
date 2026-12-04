package io.github.nabehhq.nabeh.properties;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for guard settings including DML intent detection.
 */
public class Guard {
    private boolean dmlIntentCheckEnabled = true;
    private String lexicon = "classpath:nabeh/dml-intent-lexicon.yaml";
    private List<String> dmlIntentExtraPhrases = new ArrayList<>();

    public boolean isDmlIntentCheckEnabled() {
        return dmlIntentCheckEnabled;
    }

    public void setDmlIntentCheckEnabled(boolean dmlIntentCheckEnabled) {
        this.dmlIntentCheckEnabled = dmlIntentCheckEnabled;
    }

    public String getLexicon() {
        return lexicon;
    }

    public void setLexicon(String lexicon) {
        this.lexicon = lexicon;
    }

    public List<String> getDmlIntentExtraPhrases() {
        return dmlIntentExtraPhrases;
    }

    public void setDmlIntentExtraPhrases(List<String> dmlIntentExtraPhrases) {
        this.dmlIntentExtraPhrases = dmlIntentExtraPhrases;
    }
}
