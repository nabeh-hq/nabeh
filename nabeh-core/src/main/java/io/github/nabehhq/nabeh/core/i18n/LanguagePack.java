package io.github.nabehhq.nabeh.core.i18n;

import java.util.List;
import java.util.Objects;

import org.jspecify.annotations.NullMarked;

/**
 * Immutable file-backed language pack definition combining script metadata, continuation/DML lexicons, normalizer
 * configuration, and concise LLM prompt rules for one locale tag.
 */
@NullMarked
public record LanguagePack(String tag, String foldStrategy, List<UnicodeRange> unicodeBlocks,
        List<Integer> digitZeroCodepoints, ContinuationData continuation, DmlData dml, NormalizerData normalizer,
        String plannerPromptRules, String answerPromptRules) {

    public LanguagePack {
        Objects.requireNonNull(tag, "tag must not be null");
        Objects.requireNonNull(foldStrategy, "foldStrategy must not be null");
        unicodeBlocks = List.copyOf(unicodeBlocks);
        digitZeroCodepoints = List.copyOf(digitZeroCodepoints);
        Objects.requireNonNull(continuation, "continuation must not be null");
        Objects.requireNonNull(dml, "dml must not be null");
        Objects.requireNonNull(normalizer, "normalizer must not be null");
        plannerPromptRules = plannerPromptRules == null ? "" : plannerPromptRules;
        answerPromptRules = answerPromptRules == null ? "" : answerPromptRules;
    }

    /** Inclusive Unicode code point range (for example {@code 0x0600..0x06FF}). */
    public record UnicodeRange(int start, int end) {
        public UnicodeRange {
            if (start < 0 || end < start || end > Character.MAX_CODE_POINT) {
                throw new IllegalArgumentException("Invalid unicode range: start=" + start + ", end=" + end);
            }
        }

        public boolean contains(int codePoint) {
            return codePoint >= start && codePoint <= end;
        }
    }

    /** Language-neutral continuation grammar lists loaded from {@code continuation-lexicon.yaml}. */
    public record ContinuationData(List<String> preambles, List<String> politeTails, List<String> linkers,
            List<String> nextKeywords, List<String> nextMultiwordPhrases, List<String> prevKeywords,
            List<String> prevMultiwordPhrases, List<String> pageNouns, List<String> firstModifiers,
            List<String> firstMultiwordPhrases, List<String> allKeywords, List<String> resultNouns,
            List<String> disqualifierNouns) {
        public ContinuationData {
            preambles = List.copyOf(preambles);
            politeTails = List.copyOf(politeTails);
            linkers = List.copyOf(linkers);
            nextKeywords = List.copyOf(nextKeywords);
            nextMultiwordPhrases = List.copyOf(nextMultiwordPhrases);
            prevKeywords = List.copyOf(prevKeywords);
            prevMultiwordPhrases = List.copyOf(prevMultiwordPhrases);
            pageNouns = List.copyOf(pageNouns);
            firstModifiers = List.copyOf(firstModifiers);
            firstMultiwordPhrases = List.copyOf(firstMultiwordPhrases);
            allKeywords = List.copyOf(allKeywords);
            resultNouns = List.copyOf(resultNouns);
            disqualifierNouns = List.copyOf(disqualifierNouns);
        }

        public static ContinuationData empty() {
            return new ContinuationData(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    /** Language-neutral DML intent guard lists loaded from {@code dml-intent-lexicon.yaml}. */
    public record DmlData(int lookaheadTokens, List<String> mutativeVerbs, List<String> ambiguousVerbs,
            List<String> preambles, List<String> readIntentNouns, List<String> dataObjectNouns) {
        public DmlData {
            mutativeVerbs = List.copyOf(mutativeVerbs);
            ambiguousVerbs = List.copyOf(ambiguousVerbs);
            preambles = List.copyOf(preambles);
            readIntentNouns = List.copyOf(readIntentNouns);
            dataObjectNouns = List.copyOf(dataObjectNouns);
        }

        public static DmlData empty() {
            return new DmlData(6, List.of(), List.of(), List.of(), List.of(), List.of());
        }
    }

    /** Question normalization and row-limit patterns loaded from {@code normalizer.yaml}. */
    public record NormalizerData(List<String> stopWords, List<String> temporalPatterns,
            List<String> explicitRowLimitPatterns, List<String> attachedPrefixPatterns, String conjunctionPrefix) {
        public NormalizerData {
            stopWords = List.copyOf(stopWords);
            temporalPatterns = List.copyOf(temporalPatterns);
            explicitRowLimitPatterns = List.copyOf(explicitRowLimitPatterns);
            attachedPrefixPatterns = List.copyOf(attachedPrefixPatterns);
            conjunctionPrefix = conjunctionPrefix == null ? "" : conjunctionPrefix;
        }

        public static NormalizerData empty() {
            return new NormalizerData(List.of(), List.of(), List.of(), List.of(), "");
        }
    }
}
