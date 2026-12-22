package io.github.nabehhq.nabeh.core.continuation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;

/**
 * Classifies short chat utterances as pure continuation/pagination commands using merged {@link LanguagePacks} lists, a
 * zero-residual-token grammar, and a schema-entity disqualifier. Any analytical question or ambiguous phrase returns
 * {@link ContinuationIntent#NONE} so it flows normally to the Text-to-SQL planner.
 */
public final class ContinuationIntentClassifier {

    private static final int MAX_NEXT_N = 100_000;
    private static final int MAX_GOTO_PAGE = 10_000;

    private final ContinuationLexicon lexicon;
    private final LanguagePacks packs;
    private final Set<String> schemaEntityTokens;
    private final List<List<String>> schemaEntityPhrases;

    public ContinuationIntentClassifier() {
        this(LanguagePacks.loadDefault(), null);
    }

    public ContinuationIntentClassifier(LanguagePacks packs, @Nullable SemanticModel semanticModel) {
        this(ContinuationLexicon.fromPacks(Objects.requireNonNull(packs, "packs must not be null")), semanticModel);
    }

    public ContinuationIntentClassifier(ContinuationLexicon lexicon, @Nullable SemanticModel semanticModel) {
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon must not be null");
        this.packs = lexicon.packs();
        Set<String> protectedWords = new HashSet<>(this.lexicon.grammarTokens());
        Set<String> tokens = new HashSet<>();
        List<List<String>> phrases = new ArrayList<>();
        populateSchemaEntities(semanticModel, protectedWords, tokens, phrases, this.packs);
        this.schemaEntityTokens = Set.copyOf(tokens);
        this.schemaEntityPhrases = List.copyOf(phrases);
    }

    public ContinuationIntent classify(@Nullable String utterance) {
        return classify(utterance, null);
    }

    public ContinuationIntent classify(@Nullable String utterance, @Nullable String requestedLocale) {
        if (utterance == null || utterance.isBlank()) {
            return ContinuationIntent.NONE;
        }
        String trimmed = utterance.trim();

        // 1. Raw symbol shortcuts preserve detectedLanguage=null so callers inherit the prior turn language.
        if (lexicon.symbolsNext().contains(trimmed)) {
            return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, null, trimmed);
        }
        if (lexicon.symbolsPrev().contains(trimmed)) {
            return new ContinuationIntent(ContinuationAction.PREV_PAGE, null, null, null, trimmed);
        }

        String lang = packs.detectLanguage(trimmed, requestedLocale);
        String normalized = ContinuationTextNormalizer.normalize(trimmed, packs);
        List<String> tokens = ContinuationTextNormalizer.tokenize(normalized, lexicon.commandTokens(), packs);
        if (tokens.isEmpty() || tokens.size() > lexicon.maxTokens()) {
            return ContinuationIntent.NONE;
        }

        // 2. Hard disqualifiers (schema entities + comparative/analytical nouns)
        for (String token : tokens) {
            if (lexicon.disqualifierNouns().contains(token) || schemaEntityTokens.contains(token)) {
                return ContinuationIntent.NONE;
            }
        }
        for (List<String> phrase : schemaEntityPhrases) {
            if (containsPhrase(tokens, phrase)) {
                return ContinuationIntent.NONE;
            }
        }

        // 3. Strip leading preambles and trailing polite-tails, backing off if a preamble starts a multi-word command
        int start = 0;
        while (start < tokens.size() && lexicon.preambles().contains(tokens.get(start))) {
            start++;
        }
        for (int s = start; s >= 0; s--) {
            int candidateEnd = stripPoliteTails(tokens, s, tokens.size());
            if (s < candidateEnd) {
                ContinuationIntent parsed = parseCommand(tokens.subList(s, candidateEnd), lang);
                if (parsed.isContinuation()) {
                    return parsed;
                }
            }
        }
        return ContinuationIntent.NONE;
    }

    private ContinuationIntent parseCommand(List<String> core, String lang) {
        String joined = String.join(" ", core);

        ContinuationIntent gotoIntent = parseGotoPage(core, lang, joined);
        if (gotoIntent != null) {
            return gotoIntent;
        }

        ContinuationIntent nextN = parseNextN(core, lang, joined);
        if (nextN != null) {
            return nextN;
        }

        ContinuationIntent prev = parsePrevPage(core, lang, joined);
        if (prev != null) {
            return prev;
        }

        ContinuationIntent showAll = parseShowAll(core, lang, joined);
        if (showAll != null) {
            return showAll;
        }

        ContinuationIntent next = parseNextPage(core, lang, joined);
        if (next != null) {
            return next;
        }

        return ContinuationIntent.NONE;
    }

    private @Nullable ContinuationIntent parseNextPage(List<String> core, String lang, String joined) {
        for (List<String> phrase : lexicon.nextMultiwordPhrases()) {
            if (startsWith(core, 0, phrase)) {
                int idx = skipLinkersAndTargetNouns(core, phrase.size());
                if (idx == core.size()) {
                    return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, lang, joined);
                }
            }
        }
        if (lexicon.nextKeywords().contains(core.get(0))) {
            int idx = skipLinkersAndTargetNouns(core, 1);
            if (idx == core.size()) {
                return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, lang, joined);
            }
        }
        if (core.size() == 2 && isTargetNoun(core.get(0)) && lexicon.nextKeywords().contains(core.get(1))) {
            return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, lang, joined);
        }
        return null;
    }

    private @Nullable ContinuationIntent parseNextN(List<String> core, String lang, String joined) {
        if (core.size() >= 2 && lexicon.nextKeywords().contains(core.get(0))) {
            Integer n = parseIntegerToken(core.get(1));
            if (n != null) {
                int idx = 2;
                if (idx < core.size() && lexicon.nextKeywords().contains(core.get(idx))) {
                    idx++;
                }
                while (idx < core.size() && isTargetNoun(core.get(idx))) {
                    idx++;
                }
                if (idx == core.size()) {
                    return validCountOrZero(n, lang, joined);
                }
            }
        }
        if (core.size() >= 2) {
            Integer n = parseIntegerToken(core.get(0));
            if (n != null && lexicon.nextKeywords().contains(core.get(1))) {
                int idx = 2;
                while (idx < core.size() && isTargetNoun(core.get(idx))) {
                    idx++;
                }
                if (idx == core.size()) {
                    return validCountOrZero(n, lang, joined);
                }
            }
        }
        if (core.size() >= 3 && lexicon.nextKeywords().contains(core.get(0))) {
            int idx = 1;
            while (idx < core.size() - 1 && isTargetNoun(core.get(idx))) {
                idx++;
            }
            if (idx > 1 && idx == core.size() - 1) {
                Integer n = parseIntegerToken(core.get(idx));
                if (n != null) {
                    return validCountOrZero(n, lang, joined);
                }
            }
        }
        return null;
    }

    private ContinuationIntent validCountOrZero(int n, String lang, String joined) {
        if (n < 0 || n > MAX_NEXT_N) {
            return ContinuationIntent.NONE;
        }
        return new ContinuationIntent(ContinuationAction.NEXT_N, n, null, lang, joined);
    }

    private @Nullable ContinuationIntent parsePrevPage(List<String> core, String lang, String joined) {
        for (List<String> phrase : lexicon.prevMultiwordPhrases()) {
            if (startsWith(core, 0, phrase)) {
                int idx = phrase.size();
                while (idx < core.size() && isTargetNoun(core.get(idx))) {
                    idx++;
                }
                if (idx == core.size()) {
                    return new ContinuationIntent(ContinuationAction.PREV_PAGE, null, null, lang, joined);
                }
            }
        }
        if (lexicon.prevKeywords().contains(core.get(0))) {
            int idx = 1;
            while (idx < core.size() && isTargetNoun(core.get(idx))) {
                idx++;
            }
            if (idx == core.size()) {
                return new ContinuationIntent(ContinuationAction.PREV_PAGE, null, null, lang, joined);
            }
        }
        if (core.size() == 2 && isTargetNoun(core.get(0)) && lexicon.prevKeywords().contains(core.get(1))) {
            return new ContinuationIntent(ContinuationAction.PREV_PAGE, null, null, lang, joined);
        }
        return null;
    }

    private @Nullable ContinuationIntent parseGotoPage(List<String> core, String lang, String joined) {
        for (List<String> phrase : lexicon.firstMultiwordPhrases()) {
            if (core.equals(phrase)) {
                return new ContinuationIntent(ContinuationAction.GOTO_PAGE, null, 1, lang, joined);
            }
        }
        if (core.size() == 2) {
            if (lexicon.pageNouns().contains(core.get(0))) {
                Integer page = parseIntegerToken(core.get(1));
                if (page != null && page <= MAX_GOTO_PAGE) {
                    return new ContinuationIntent(ContinuationAction.GOTO_PAGE, null, page, lang, joined);
                }
                if (lexicon.firstModifiers().contains(core.get(1))) {
                    return new ContinuationIntent(ContinuationAction.GOTO_PAGE, null, 1, lang, joined);
                }
            }
            if (lexicon.firstModifiers().contains(core.get(0)) && lexicon.pageNouns().contains(core.get(1))) {
                return new ContinuationIntent(ContinuationAction.GOTO_PAGE, null, 1, lang, joined);
            }
        }
        return null;
    }

    private @Nullable ContinuationIntent parseShowAll(List<String> core, String lang, String joined) {
        if (lexicon.allKeywords().contains(core.get(0))) {
            int idx = 1;
            int linkerStart = idx;
            while (idx < core.size() && lexicon.linkers().contains(core.get(idx))) {
                idx++;
            }
            boolean hasLinker = idx > linkerStart;
            int nounStart = idx;
            while (idx < core.size() && lexicon.resultNouns().contains(core.get(idx))) {
                idx++;
            }
            boolean hasNoun = idx > nounStart;
            if (idx == core.size() && (!hasLinker || hasNoun)) {
                return new ContinuationIntent(ContinuationAction.SHOW_ALL, null, null, lang, joined);
            }
        }
        if (core.size() == 2 && lexicon.resultNouns().contains(core.get(0))
                && lexicon.allKeywords().contains(core.get(1))) {
            return new ContinuationIntent(ContinuationAction.SHOW_ALL, null, null, lang, joined);
        }
        return null;
    }

    private int stripPoliteTails(List<String> tokens, int start, int end) {
        boolean matched = true;
        int curEnd = end;
        while (matched && curEnd > start) {
            matched = false;
            for (List<String> tail : lexicon.politeTailPhrases()) {
                if (curEnd - start >= tail.size() && endsWith(tokens, curEnd, tail)) {
                    curEnd -= tail.size();
                    matched = true;
                    break;
                }
            }
        }
        return curEnd;
    }

    private int skipLinkersAndTargetNouns(List<String> core, int startIdx) {
        int idx = startIdx;
        int linkerStart = idx;
        while (idx < core.size() && lexicon.linkers().contains(core.get(idx))) {
            idx++;
        }
        boolean hasLinker = idx > linkerStart;
        int nounStart = idx;
        while (idx < core.size() && isTargetNoun(core.get(idx))) {
            idx++;
        }
        boolean hasTargetNoun = idx > nounStart;
        if (hasLinker && !hasTargetNoun) {
            return -1;
        }
        return idx;
    }

    private boolean isTargetNoun(String token) {
        return lexicon.pageNouns().contains(token) || lexicon.resultNouns().contains(token);
    }

    private static boolean startsWith(List<String> tokens, int offset, List<String> phrase) {
        if (offset + phrase.size() > tokens.size()) {
            return false;
        }
        for (int i = 0; i < phrase.size(); i++) {
            if (!Objects.equals(tokens.get(offset + i), phrase.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean endsWith(List<String> tokens, int endExclusive, List<String> phrase) {
        int offset = endExclusive - phrase.size();
        if (offset < 0) {
            return false;
        }
        return startsWith(tokens, offset, phrase);
    }

    private static @Nullable Integer parseIntegerToken(String token) {
        if (token.isEmpty() || token.length() > 9) {
            return null;
        }
        for (int i = 0; i < token.length(); i++) {
            if (!Character.isDigit(token.charAt(i))) {
                return null;
            }
        }
        try {
            long val = Long.parseLong(token);
            return val > Integer.MAX_VALUE ? null : (int) val;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean containsPhrase(List<String> tokens, List<String> phrase) {
        int limit = tokens.size() - phrase.size();
        for (int i = 0; i <= limit; i++) {
            if (startsWith(tokens, i, phrase)) {
                return true;
            }
        }
        return false;
    }

    private static void populateSchemaEntities(@Nullable SemanticModel model, Set<String> protectedWords,
            Set<String> targetTokens, List<List<String>> targetPhrases, LanguagePacks packs) {
        if (model == null) {
            return;
        }
        for (SemanticTable table : model.tables()) {
            addEntityToken(table.name(), protectedWords, targetTokens, targetPhrases, packs);
            for (String syn : table.synonyms()) {
                addEntityToken(syn, protectedWords, targetTokens, targetPhrases, packs);
            }
            for (SemanticColumn col : table.columns()) {
                addEntityToken(col.name(), protectedWords, targetTokens, targetPhrases, packs);
            }
        }
        for (SemanticBusinessTerm term : model.businessTerms()) {
            addEntityToken(term.term(), protectedWords, targetTokens, targetPhrases, packs);
            for (String syn : term.synonyms()) {
                addEntityToken(syn, protectedWords, targetTokens, targetPhrases, packs);
            }
        }
    }

    private static void addEntityToken(@Nullable String raw, Set<String> protectedWords, Set<String> targetTokens,
            List<List<String>> targetPhrases, LanguagePacks packs) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        String norm = ContinuationTextNormalizer.normalize(raw, packs);
        List<String> parts = new ArrayList<>();
        for (String part : norm.split("\\s+")) {
            if (!part.isEmpty()) {
                parts.add(part);
                if (!protectedWords.contains(part)) {
                    targetTokens.add(part);
                }
            }
        }
        if (parts.size() > 1) {
            targetPhrases.add(List.copyOf(parts));
        }
    }
}
