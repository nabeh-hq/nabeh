package io.github.nabehhq.nabeh.core.guard;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

/**
 * Rejects questions that ask to change stored data before any model call. Verb, preamble, and noun lists come from
 * {@link DmlIntentLexicon} merged across all built-in and configured {@link LanguagePacks}.
 */
public class DmlIntentGuard {

    public record DmlIntentResult(boolean mutative, @Nullable String matchedPhrase) {
    }

    private final DmlIntentLexicon lexicon;
    private final LanguagePacks packs;

    public DmlIntentGuard() {
        this(LanguagePacks.loadDefault());
    }

    public DmlIntentGuard(LanguagePacks packs) {
        this(DmlIntentLexicon.fromPacks(Objects.requireNonNull(packs, "packs must not be null")));
    }

    public DmlIntentGuard(DmlIntentLexicon lexicon) {
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon must not be null");
        this.packs = lexicon.packs();
    }

    public DmlIntentResult check(String question) {
        if (question == null || question.isBlank()) {
            return new DmlIntentResult(false, null);
        }

        String normalized = DmlIntentText.normalize(question, packs);
        List<String> tokens = DmlIntentText.tokens(normalized);
        if (tokens.isEmpty()) {
            return new DmlIntentResult(false, null);
        }

        int idx = 0;
        while (idx < tokens.size() && lexicon.preambles().contains(tokens.get(idx))) {
            idx++;
        }
        if (idx >= tokens.size()) {
            return new DmlIntentResult(false, null);
        }
        String first = tokens.get(idx);
        if (lexicon.mutativeVerbs().contains(first)) {
            return new DmlIntentResult(true, first);
        }
        if (lexicon.ambiguousVerbs().contains(first)) {
            if (hasNoun(tokens, idx, lexicon.readIntentNouns())) {
                return new DmlIntentResult(false, null);
            }
            if (hasNoun(tokens, idx, lexicon.dataObjectNouns())) {
                return new DmlIntentResult(true, first);
            }
        }
        return new DmlIntentResult(false, null);
    }

    private boolean hasNoun(List<String> tokens, int verbIdx, Set<String> nouns) {
        int end = Math.min(tokens.size(), verbIdx + 1 + lexicon.lookaheadTokens());
        for (int i = verbIdx + 1; i < end; i++) {
            String token = tokens.get(i);
            if (lexicon.preambles().contains(token)) {
                continue;
            }
            if (nouns.contains(token)) {
                return true;
            }
        }
        return false;
    }
}
