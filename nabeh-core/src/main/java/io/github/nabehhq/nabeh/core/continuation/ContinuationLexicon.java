package io.github.nabehhq.nabeh.core.continuation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.github.nabehhq.nabeh.core.i18n.LanguagePack;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

/**
 * Merged continuation grammar word and phrase lists built from {@link LanguagePacks} and
 * {@code packs/_common/continuation-symbols.yaml}.
 */
public final class ContinuationLexicon {

    private final LanguagePacks packs;
    private final int maxTokens;
    private final Set<String> preambles;
    private final List<List<String>> politeTailPhrases;
    private final Set<String> linkers;
    private final Set<String> nextKeywords;
    private final List<List<String>> nextMultiwordPhrases;
    private final Set<String> prevKeywords;
    private final List<List<String>> prevMultiwordPhrases;
    private final Set<String> pageNouns;
    private final Set<String> firstModifiers;
    private final List<List<String>> firstMultiwordPhrases;
    private final Set<String> allKeywords;
    private final Set<String> resultNouns;
    private final Set<String> symbolsNext;
    private final Set<String> symbolsPrev;
    private final Set<String> disqualifierNouns;
    private final Set<String> commandTokens;
    private final Set<String> grammarTokens;

    private ContinuationLexicon(LanguagePacks packs, int maxTokens, Set<String> preambles,
            List<List<String>> politeTailPhrases, Set<String> linkers, Set<String> nextKeywords,
            List<List<String>> nextMultiwordPhrases, Set<String> prevKeywords, List<List<String>> prevMultiwordPhrases,
            Set<String> pageNouns, Set<String> firstModifiers, List<List<String>> firstMultiwordPhrases,
            Set<String> allKeywords, Set<String> resultNouns, Set<String> symbolsNext, Set<String> symbolsPrev,
            Set<String> disqualifierNouns) {
        this.packs = packs;
        this.maxTokens = maxTokens;
        this.preambles = preambles;
        this.politeTailPhrases = politeTailPhrases;
        this.linkers = linkers;
        this.nextKeywords = nextKeywords;
        this.nextMultiwordPhrases = nextMultiwordPhrases;
        this.prevKeywords = prevKeywords;
        this.prevMultiwordPhrases = prevMultiwordPhrases;
        this.pageNouns = pageNouns;
        this.firstModifiers = firstModifiers;
        this.firstMultiwordPhrases = firstMultiwordPhrases;
        this.allKeywords = allKeywords;
        this.resultNouns = resultNouns;
        this.symbolsNext = symbolsNext;
        this.symbolsPrev = symbolsPrev;
        this.disqualifierNouns = disqualifierNouns;

        Set<String> allCmd = new LinkedHashSet<>();
        allCmd.addAll(nextKeywords);
        allCmd.addAll(prevKeywords);
        allCmd.addAll(pageNouns);
        allCmd.addAll(firstModifiers);
        allCmd.addAll(allKeywords);
        allCmd.addAll(resultNouns);
        this.commandTokens = Set.copyOf(allCmd);

        Set<String> allGrammar = new LinkedHashSet<>(allCmd);
        allGrammar.addAll(preambles);
        allGrammar.addAll(linkers);
        politeTailPhrases.forEach(allGrammar::addAll);
        nextMultiwordPhrases.forEach(allGrammar::addAll);
        prevMultiwordPhrases.forEach(allGrammar::addAll);
        firstMultiwordPhrases.forEach(allGrammar::addAll);
        this.grammarTokens = Set.copyOf(allGrammar);
    }

    /** Builds one merged lexicon from all loaded language packs (including disabled locales). */
    public static ContinuationLexicon fromPacks(LanguagePacks packs) {
        Objects.requireNonNull(packs, "packs must not be null");
        Set<String> preambles = new LinkedHashSet<>();
        List<String> politeTails = new ArrayList<>();
        Set<String> linkers = new LinkedHashSet<>();
        Set<String> nextKeywords = new LinkedHashSet<>();
        List<String> nextPhrases = new ArrayList<>();
        Set<String> prevKeywords = new LinkedHashSet<>();
        List<String> prevPhrases = new ArrayList<>();
        Set<String> pageNouns = new LinkedHashSet<>();
        Set<String> firstModifiers = new LinkedHashSet<>();
        List<String> firstPhrases = new ArrayList<>();
        Set<String> allKeywords = new LinkedHashSet<>();
        Set<String> resultNouns = new LinkedHashSet<>();
        Set<String> disqualifiers = new LinkedHashSet<>();

        for (LanguagePack pack : packs.allPacks()) {
            LanguagePack.ContinuationData c = pack.continuation();
            addNormalizedWords(c.preambles(), preambles, packs);
            politeTails.addAll(c.politeTails());
            addNormalizedWords(c.linkers(), linkers, packs);
            addNormalizedWords(c.nextKeywords(), nextKeywords, packs);
            nextPhrases.addAll(c.nextMultiwordPhrases());
            addNormalizedWords(c.prevKeywords(), prevKeywords, packs);
            prevPhrases.addAll(c.prevMultiwordPhrases());
            addNormalizedWords(c.pageNouns(), pageNouns, packs);
            addNormalizedWords(c.firstModifiers(), firstModifiers, packs);
            firstPhrases.addAll(c.firstMultiwordPhrases());
            addNormalizedWords(c.allKeywords(), allKeywords, packs);
            addNormalizedWords(c.resultNouns(), resultNouns, packs);
            addNormalizedWords(c.disqualifierNouns(), disqualifiers, packs);
        }

        return new ContinuationLexicon(packs, packs.continuationMaxTokens(), Set.copyOf(preambles),
                normalizePhrases(politeTails, packs), Set.copyOf(linkers), Set.copyOf(nextKeywords),
                normalizePhrases(nextPhrases, packs), Set.copyOf(prevKeywords), normalizePhrases(prevPhrases, packs),
                Set.copyOf(pageNouns), Set.copyOf(firstModifiers), normalizePhrases(firstPhrases, packs),
                Set.copyOf(allKeywords), Set.copyOf(resultNouns), packs.symbolsNext(), packs.symbolsPrev(),
                Set.copyOf(disqualifiers));
    }

    LanguagePacks packs() {
        return packs;
    }

    int maxTokens() {
        return maxTokens;
    }

    Set<String> preambles() {
        return preambles;
    }

    List<List<String>> politeTailPhrases() {
        return politeTailPhrases;
    }

    Set<String> linkers() {
        return linkers;
    }

    Set<String> nextKeywords() {
        return nextKeywords;
    }

    List<List<String>> nextMultiwordPhrases() {
        return nextMultiwordPhrases;
    }

    Set<String> prevKeywords() {
        return prevKeywords;
    }

    List<List<String>> prevMultiwordPhrases() {
        return prevMultiwordPhrases;
    }

    Set<String> pageNouns() {
        return pageNouns;
    }

    Set<String> firstModifiers() {
        return firstModifiers;
    }

    List<List<String>> firstMultiwordPhrases() {
        return firstMultiwordPhrases;
    }

    Set<String> allKeywords() {
        return allKeywords;
    }

    Set<String> resultNouns() {
        return resultNouns;
    }

    Set<String> symbolsNext() {
        return symbolsNext;
    }

    Set<String> symbolsPrev() {
        return symbolsPrev;
    }

    Set<String> disqualifierNouns() {
        return disqualifierNouns;
    }

    Set<String> commandTokens() {
        return commandTokens;
    }

    Set<String> grammarTokens() {
        return grammarTokens;
    }

    private static void addNormalizedWords(List<String> values, Set<String> target, LanguagePacks packs) {
        for (String v : values) {
            if (v == null || v.isBlank()) {
                continue;
            }
            String norm = ContinuationTextNormalizer.normalize(v, packs);
            if (!norm.isEmpty()) {
                target.add(norm);
            }
        }
    }

    private static List<List<String>> normalizePhrases(List<String> values, LanguagePacks packs) {
        Set<List<String>> unique = new LinkedHashSet<>();
        for (String v : values) {
            if (v == null || v.isBlank()) {
                continue;
            }
            String norm = ContinuationTextNormalizer.normalize(v, packs);
            List<String> tokens = ContinuationTextNormalizer.tokenize(norm, Set.of(), packs);
            if (!tokens.isEmpty()) {
                unique.add(tokens);
            }
        }
        List<List<String>> phrases = new ArrayList<>(unique);
        // Sort longest phrases first for greedy prefix/suffix matching
        phrases.sort((a, b) -> Integer.compare(b.size(), a.size()));
        return List.copyOf(phrases);
    }
}
