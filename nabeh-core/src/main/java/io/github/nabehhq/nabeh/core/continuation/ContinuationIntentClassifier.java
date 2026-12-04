package io.github.nabehhq.nabeh.core.continuation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;

/**
 * Classifies short bilingual (English & Arabic) chat utterances as pure continuation/pagination commands using a
 * zero-residual-token grammar and schema-entity disqualifier. Any analytical question or ambiguous phrase returns
 * {@link ContinuationIntent#NONE} so it flows normally to the Text-to-SQL planner.
 */
public final class ContinuationIntentClassifier {

    private static final int MAX_NEXT_N = 100_000;
    private static final int MAX_GOTO_PAGE = 10_000;

    private static final Set<String> PROTECTED_NAVIGATION_WORDS = Set.of("more", "next", "continue", "previous", "prev",
            "page", "المزيد", "التالي", "السابق", "كمل", "صفحه");

    private final ContinuationLexicon lexicon;
    private final List<List<String>> extraPhrases;
    private final Set<String> schemaEntityTokens;
    private final List<List<String>> schemaEntityPhrases;

    public ContinuationIntentClassifier() {
        this(ContinuationLexicon.loadDefault(), List.of(), null);
    }

    public ContinuationIntentClassifier(ContinuationLexicon lexicon, Collection<String> extraPhrases,
            @Nullable SemanticModel semanticModel) {
        this.lexicon = lexicon != null ? lexicon : ContinuationLexicon.loadDefault();
        if (extraPhrases == null || extraPhrases.isEmpty()) {
            this.extraPhrases = List.of();
        } else {
            this.extraPhrases = extraPhrases
                    .stream().filter(p -> p != null && !p.isBlank()).map(p -> ContinuationTextNormalizer
                            .tokenize(ContinuationTextNormalizer.normalize(p), this.lexicon.commandTokens()))
                    .filter(tokens -> !tokens.isEmpty()).toList();
        }
        Set<String> protectedWords = new HashSet<>(PROTECTED_NAVIGATION_WORDS);
        protectedWords.addAll(this.lexicon.grammarTokens());
        Set<String> tokens = new HashSet<>();
        List<List<String>> phrases = new ArrayList<>();
        populateSchemaEntities(semanticModel, protectedWords, tokens, phrases);
        this.schemaEntityTokens = Set.copyOf(tokens);
        this.schemaEntityPhrases = List.copyOf(phrases);
    }

    public ContinuationIntent classify(@Nullable String utterance) {
        if (utterance == null || utterance.isBlank()) {
            return ContinuationIntent.NONE;
        }
        String trimmed = utterance.trim();

        // 1. Raw symbol shortcuts before punctuation stripping
        if (lexicon.symbolsNext().contains(trimmed)) {
            return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, null, trimmed);
        }
        if (lexicon.symbolsPrev().contains(trimmed)) {
            return new ContinuationIntent(ContinuationAction.PREV_PAGE, null, null, null, trimmed);
        }

        String lang = ContinuationTextNormalizer.containsArabicScript(trimmed) ? "ar" : "en";
        String normalized = ContinuationTextNormalizer.normalize(trimmed);
        List<String> tokens = ContinuationTextNormalizer.tokenize(normalized, lexicon.commandTokens());
        if (tokens.isEmpty() || tokens.size() > lexicon.maxTokens()) {
            return ContinuationIntent.NONE;
        }

        // 2. Explicit operator-configured extra phrases (exact token sequence match)
        for (List<String> extra : extraPhrases) {
            if (tokens.equals(extra)) {
                return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, lang, String.join(" ", extra));
            }
        }

        // 3. Hard disqualifiers (schema entities + comparative/analytical nouns)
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

        // 4. Strip leading preambles and trailing polite-tails, backing off if a preamble starts a multi-word command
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

        // Check GOTO_PAGE first ("first page", "الصفحة الأولى", "page 3", "start over")
        ContinuationIntent gotoIntent = parseGotoPage(core, lang, joined);
        if (gotoIntent != null) {
            return gotoIntent;
        }

        // Check NEXT_N (Guardrail #1: at least one NEXT_KEYWORD is strictly required)
        ContinuationIntent nextN = parseNextN(core, lang, joined);
        if (nextN != null) {
            return nextN;
        }

        // Check PREV_PAGE
        ContinuationIntent prev = parsePrevPage(core, lang, joined);
        if (prev != null) {
            return prev;
        }

        // Check SHOW_ALL
        ContinuationIntent showAll = parseShowAll(core, lang, joined);
        if (showAll != null) {
            return showAll;
        }

        // Check NEXT_PAGE
        ContinuationIntent next = parseNextPage(core, lang, joined);
        if (next != null) {
            return next;
        }

        return ContinuationIntent.NONE;
    }

    private @Nullable ContinuationIntent parseNextPage(List<String> core, String lang, String joined) {
        // Multiword phrase prefix + [LINKER]* + [target_noun]*
        for (List<String> phrase : lexicon.nextMultiwordPhrases()) {
            if (startsWith(core, 0, phrase)) {
                int idx = skipLinkersAndTargetNouns(core, phrase.size());
                if (idx == core.size()) {
                    return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, lang, joined);
                }
            }
        }
        // NEXT_KEYWORD [LINKER]* [target_noun]*
        if (lexicon.nextKeywords().contains(core.get(0))) {
            int idx = skipLinkersAndTargetNouns(core, 1);
            if (idx == core.size()) {
                return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, lang, joined);
            }
        }
        // target_noun NEXT_KEYWORD (e.g. "الصفحة التالية", "النتائج التالية")
        if (core.size() == 2 && isTargetNoun(core.get(0)) && lexicon.nextKeywords().contains(core.get(1))) {
            return new ContinuationIntent(ContinuationAction.NEXT_PAGE, null, null, lang, joined);
        }
        return null;
    }

    private @Nullable ContinuationIntent parseNextN(List<String> core, String lang, String joined) {
        // Pattern 1: NEXT_KEYWORD NUMBER [NEXT_KEYWORD]? [target_noun]*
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
        // Pattern 2: NUMBER NEXT_KEYWORD [target_noun]*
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
        // Pattern 3: NEXT_KEYWORD [target_noun]+ NUMBER (e.g. "التالي 50" or "التالي الصفوف 50")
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
            Set<String> targetTokens, List<List<String>> targetPhrases) {
        if (model == null) {
            return;
        }
        for (SemanticTable table : model.tables()) {
            addEntityToken(table.name(), protectedWords, targetTokens, targetPhrases);
            for (String syn : table.synonyms()) {
                addEntityToken(syn, protectedWords, targetTokens, targetPhrases);
            }
            for (SemanticColumn col : table.columns()) {
                addEntityToken(col.name(), protectedWords, targetTokens, targetPhrases);
            }
        }
        for (SemanticBusinessTerm term : model.businessTerms()) {
            addEntityToken(term.term(), protectedWords, targetTokens, targetPhrases);
            for (String syn : term.synonyms()) {
                addEntityToken(syn, protectedWords, targetTokens, targetPhrases);
            }
        }
    }

    private static void addEntityToken(@Nullable String raw, Set<String> protectedWords, Set<String> targetTokens,
            List<List<String>> targetPhrases) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        String norm = ContinuationTextNormalizer.normalize(raw);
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
