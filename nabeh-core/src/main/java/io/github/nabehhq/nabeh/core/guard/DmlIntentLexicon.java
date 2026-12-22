package io.github.nabehhq.nabeh.core.guard;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.github.nabehhq.nabeh.core.i18n.LanguagePack;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

/**
 * Language-neutral merged DML intent guard lexicon built from all registered {@link LanguagePacks}.
 */
public final class DmlIntentLexicon {

    private final LanguagePacks packs;
    private final Set<String> mutativeVerbs;
    private final Set<String> ambiguousVerbs;
    private final Set<String> preambles;
    private final Set<String> readIntentNouns;
    private final Set<String> dataObjectNouns;
    private final int lookaheadTokens;

    private DmlIntentLexicon(LanguagePacks packs, Set<String> mutativeVerbs, Set<String> ambiguousVerbs,
            Set<String> preambles, Set<String> readIntentNouns, Set<String> dataObjectNouns, int lookaheadTokens) {
        this.packs = packs;
        this.mutativeVerbs = mutativeVerbs;
        this.ambiguousVerbs = ambiguousVerbs;
        this.preambles = preambles;
        this.readIntentNouns = readIntentNouns;
        this.dataObjectNouns = dataObjectNouns;
        this.lookaheadTokens = lookaheadTokens;
    }

    /** Builds one merged DML guard lexicon from every registered pack (including disabled UI locales). */
    public static DmlIntentLexicon fromPacks(LanguagePacks packs) {
        Objects.requireNonNull(packs, "packs must not be null");
        Set<String> mutative = new LinkedHashSet<>();
        Set<String> ambiguous = new LinkedHashSet<>();
        Set<String> preambles = new LinkedHashSet<>();
        Set<String> readIntent = new LinkedHashSet<>();
        Set<String> dataObjects = new LinkedHashSet<>();
        int lookahead = 6;
        for (LanguagePack pack : packs.allPacks()) {
            LanguagePack.DmlData d = pack.dml();
            lookahead = Math.max(lookahead, d.lookaheadTokens());
            addNormalized(d.mutativeVerbs(), mutative, packs);
            addNormalized(d.ambiguousVerbs(), ambiguous, packs);
            addNormalized(d.preambles(), preambles, packs);
            addNormalized(d.readIntentNouns(), readIntent, packs);
            addNormalized(d.dataObjectNouns(), dataObjects, packs);
        }
        return new DmlIntentLexicon(packs, Set.copyOf(mutative), Set.copyOf(ambiguous), Set.copyOf(preambles),
                Set.copyOf(readIntent), Set.copyOf(dataObjects), lookahead);
    }

    LanguagePacks packs() {
        return packs;
    }

    Set<String> mutativeVerbs() {
        return mutativeVerbs;
    }

    Set<String> ambiguousVerbs() {
        return ambiguousVerbs;
    }

    Set<String> preambles() {
        return preambles;
    }

    Set<String> readIntentNouns() {
        return readIntentNouns;
    }

    Set<String> dataObjectNouns() {
        return dataObjectNouns;
    }

    int lookaheadTokens() {
        return lookaheadTokens;
    }

    private static void addNormalized(List<String> values, Set<String> target, LanguagePacks packs) {
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String norm = DmlIntentText.normalize(value, packs);
            if (!norm.isEmpty()) {
                target.add(norm);
            }
        }
    }
}
