package io.github.nabehhq.nabeh.core.continuation;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Word and phrase lists used by {@link ContinuationIntentClassifier}. Loaded from
 * {@code classpath:nabeh/continuation-lexicon.yaml} by default.
 */
public final class ContinuationLexicon {

    public static final String DEFAULT_LOCATION = "classpath:nabeh/continuation-lexicon.yaml";

    private static final YAMLMapper YAML = YAMLMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();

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

    private ContinuationLexicon(int maxTokens, Set<String> preambles, List<List<String>> politeTailPhrases,
            Set<String> linkers, Set<String> nextKeywords, List<List<String>> nextMultiwordPhrases,
            Set<String> prevKeywords, List<List<String>> prevMultiwordPhrases, Set<String> pageNouns,
            Set<String> firstModifiers, List<List<String>> firstMultiwordPhrases, Set<String> allKeywords,
            Set<String> resultNouns, Set<String> symbolsNext, Set<String> symbolsPrev, Set<String> disqualifierNouns) {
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

    public static ContinuationLexicon loadDefault() {
        return load(DEFAULT_LOCATION);
    }

    public static ContinuationLexicon load(@Nullable String location) {
        String resolved = location == null || location.isBlank() ? DEFAULT_LOCATION : location.trim();
        try {
            if (resolved.startsWith("classpath:")) {
                return parse(readClasspath(resolved.substring("classpath:".length()).replaceFirst("^/", "")));
            }
            if (resolved.startsWith("file:")) {
                return parse(Files.readString(Path.of(URI.create(resolved))));
            }
            Path path = Path.of(resolved);
            if (Files.exists(path)) {
                return parse(Files.readString(path));
            }
            return parse(readClasspath(resolved));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read continuation lexicon at " + resolved, e);
        }
    }

    public static ContinuationLexicon parse(String yaml) {
        Objects.requireNonNull(yaml, "yaml must not be null");
        Raw raw;
        try {
            raw = YAML.readValue(yaml, Raw.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse continuation lexicon: " + e.getMessage(), e);
        }
        if (raw == null) {
            throw new IllegalStateException("Continuation lexicon is empty");
        }
        int maxTokens = raw.maxTokens <= 0 ? 10 : raw.maxTokens;
        return new ContinuationLexicon(maxTokens, normalizeWordSet(raw.preambles, "preambles"),
                normalizePhrases(raw.politeTails, "polite-tails"), normalizeWordSet(raw.linkers, "linkers"),
                normalizeWordSet(raw.nextKeywords, "next-keywords"),
                normalizePhrases(raw.nextMultiwordPhrases, "next-multiword-phrases"),
                normalizeWordSet(raw.prevKeywords, "prev-keywords"),
                normalizePhrases(raw.prevMultiwordPhrases, "prev-multiword-phrases"),
                normalizeWordSet(raw.pageNouns, "page-nouns"), normalizeWordSet(raw.firstModifiers, "first-modifiers"),
                normalizePhrases(raw.firstMultiwordPhrases, "first-multiword-phrases"),
                normalizeWordSet(raw.allKeywords, "all-keywords"), normalizeWordSet(raw.resultNouns, "result-nouns"),
                normalizeSymbolSet(raw.symbolsNext, "symbols-next"),
                normalizeSymbolSet(raw.symbolsPrev, "symbols-prev"),
                normalizeWordSet(raw.disqualifierNouns, "disqualifier-nouns"));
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

    private static Set<String> normalizeWordSet(@Nullable List<String> values, String key) {
        if (values == null) {
            throw new IllegalStateException("Continuation lexicon is missing '" + key + "'");
        }
        Set<String> set = new LinkedHashSet<>();
        for (String v : values) {
            if (v == null || v.isBlank()) {
                continue;
            }
            String norm = ContinuationTextNormalizer.normalize(v);
            if (!norm.isEmpty()) {
                set.add(norm);
            }
        }
        return Set.copyOf(set);
    }

    private static List<List<String>> normalizePhrases(@Nullable List<String> values, String key) {
        if (values == null) {
            throw new IllegalStateException("Continuation lexicon is missing '" + key + "'");
        }
        List<List<String>> phrases = new ArrayList<>();
        for (String v : values) {
            if (v == null || v.isBlank()) {
                continue;
            }
            String norm = ContinuationTextNormalizer.normalize(v);
            List<String> tokens = ContinuationTextNormalizer.tokenize(norm, Set.of());
            if (!tokens.isEmpty()) {
                phrases.add(tokens);
            }
        }
        // Sort longest phrases first for greedy prefix/suffix matching
        phrases.sort((a, b) -> Integer.compare(b.size(), a.size()));
        return List.copyOf(phrases);
    }

    private static Set<String> normalizeSymbolSet(@Nullable List<String> values, String key) {
        if (values == null) {
            throw new IllegalStateException("Continuation lexicon is missing '" + key + "'");
        }
        Set<String> set = new LinkedHashSet<>();
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                set.add(v.trim());
            }
        }
        return Set.copyOf(set);
    }

    private static String readClasspath(String resource) throws IOException {
        String path = resource.startsWith("/") ? resource.substring(1) : resource;
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = ContinuationLexicon.class.getClassLoader();
        }
        try (InputStream in = loader.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Continuation lexicon resource not found: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private record Raw(@JsonProperty("max-tokens") int maxTokens, @JsonProperty("preambles") List<String> preambles,
            @JsonProperty("polite-tails") List<String> politeTails, @JsonProperty("linkers") List<String> linkers,
            @JsonProperty("next-keywords") List<String> nextKeywords,
            @JsonProperty("next-multiword-phrases") List<String> nextMultiwordPhrases,
            @JsonProperty("prev-keywords") List<String> prevKeywords,
            @JsonProperty("prev-multiword-phrases") List<String> prevMultiwordPhrases,
            @JsonProperty("page-nouns") List<String> pageNouns,
            @JsonProperty("first-modifiers") List<String> firstModifiers,
            @JsonProperty("first-multiword-phrases") List<String> firstMultiwordPhrases,
            @JsonProperty("all-keywords") List<String> allKeywords,
            @JsonProperty("result-nouns") List<String> resultNouns,
            @JsonProperty("symbols-next") List<String> symbolsNext,
            @JsonProperty("symbols-prev") List<String> symbolsPrev,
            @JsonProperty("disqualifier-nouns") List<String> disqualifierNouns) {
    }
}
