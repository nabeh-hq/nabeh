package io.github.nabehhq.nabeh.core.guard;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

/**
 * Rejects questions that ask to change stored data before any model call. Verb, preamble, and noun lists come from
 * {@link DmlIntentLexicon}.
 */
public class DmlIntentGuard {

    public record DmlIntentResult(boolean mutative, @Nullable String matchedPhrase) {
    }

    private final DmlIntentLexicon lexicon;
    private final List<Phrase> extraPhrases;

    public DmlIntentGuard() {
        this(DmlIntentLexicon.loadDefault(), List.of());
    }

    public DmlIntentGuard(Collection<String> extraPhrases) {
        this(DmlIntentLexicon.loadDefault(), extraPhrases);
    }

    public DmlIntentGuard(DmlIntentLexicon lexicon, Collection<String> extraPhrases) {
        this.lexicon = lexicon != null ? lexicon : DmlIntentLexicon.loadDefault();
        if (extraPhrases == null || extraPhrases.isEmpty()) {
            this.extraPhrases = List.of();
        } else {
            this.extraPhrases = extraPhrases.stream().filter(phrase -> phrase != null && !phrase.isBlank())
                    .map(phrase -> new Phrase(DmlIntentText.normalize(phrase)))
                    .filter(phrase -> !phrase.normalized.isBlank()).toList();
        }
    }

    public DmlIntentResult check(String question) {
        if (question == null || question.isBlank()) {
            return new DmlIntentResult(false, null);
        }

        String normalized = DmlIntentText.normalize(question);
        for (Phrase extra : extraPhrases) {
            if (extra.pattern.matcher(normalized).find()) {
                return new DmlIntentResult(true, extra.normalized);
            }
        }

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
        if (lexicon.englishMutativeVerbs().contains(first) || lexicon.arabicMutativeVerbs().contains(first)) {
            return new DmlIntentResult(true, first);
        }
        if (lexicon.englishAmbiguousVerbs().contains(first)) {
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

    private record Phrase(String normalized, Pattern pattern) {
        private Phrase(String normalized) {
            this(normalized,
                    Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(normalized) + "(?![\\p{L}\\p{N}_])"));
        }
    }
}
