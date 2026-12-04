package io.github.nabehhq.nabeh.core.guard;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Word lists used by {@link DmlIntentGuard}. The shipped lists live in {@code classpath:nabeh/dml-intent-lexicon.yaml}.
 */
public final class DmlIntentLexicon {

    public static final String DEFAULT_LOCATION = "classpath:nabeh/dml-intent-lexicon.yaml";

    private static final YAMLMapper YAML = YAMLMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();

    private final Set<String> englishMutativeVerbs;
    private final Set<String> englishAmbiguousVerbs;
    private final Set<String> arabicMutativeVerbs;
    private final Set<String> preambles;
    private final Set<String> readIntentNouns;
    private final Set<String> dataObjectNouns;
    private final int lookaheadTokens;

    private DmlIntentLexicon(Set<String> englishMutativeVerbs, Set<String> englishAmbiguousVerbs,
            Set<String> arabicMutativeVerbs, Set<String> preambles, Set<String> readIntentNouns,
            Set<String> dataObjectNouns, int lookaheadTokens) {
        this.englishMutativeVerbs = englishMutativeVerbs;
        this.englishAmbiguousVerbs = englishAmbiguousVerbs;
        this.arabicMutativeVerbs = arabicMutativeVerbs;
        this.preambles = preambles;
        this.readIntentNouns = readIntentNouns;
        this.dataObjectNouns = dataObjectNouns;
        this.lookaheadTokens = lookaheadTokens;
    }

    public static DmlIntentLexicon loadDefault() {
        return load(DEFAULT_LOCATION);
    }

    public static DmlIntentLexicon load(String location) {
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
            throw new IllegalStateException("Failed to read DML intent lexicon at " + resolved, e);
        }
    }

    public static DmlIntentLexicon parse(String yaml) {
        Objects.requireNonNull(yaml, "yaml must not be null");
        Raw raw;
        try {
            raw = YAML.readValue(yaml, Raw.class);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse DML intent lexicon: " + e.getMessage(), e);
        }
        if (raw == null) {
            throw new IllegalStateException("DML intent lexicon is empty");
        }
        int lookahead = raw.lookaheadTokens <= 0 ? 6 : raw.lookaheadTokens;
        return new DmlIntentLexicon(normalizeAll(raw.englishMutativeVerbs, "english-mutative-verbs"),
                normalizeAll(raw.englishAmbiguousVerbs, "english-ambiguous-verbs"),
                normalizeAll(raw.arabicMutativeVerbs, "arabic-mutative-verbs"),
                normalizeAll(raw.preambles, "preambles"), normalizeAll(raw.readIntentNouns, "read-intent-nouns"),
                normalizeAll(raw.dataObjectNouns, "data-object-nouns"), lookahead);
    }

    Set<String> englishMutativeVerbs() {
        return englishMutativeVerbs;
    }

    Set<String> englishAmbiguousVerbs() {
        return englishAmbiguousVerbs;
    }

    Set<String> arabicMutativeVerbs() {
        return arabicMutativeVerbs;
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

    private static Set<String> normalizeAll(List<String> values, String key) {
        if (values == null) {
            throw new IllegalStateException("DML intent lexicon is missing '" + key + "'");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            normalized.add(DmlIntentText.normalize(value));
        }
        return Set.copyOf(normalized);
    }

    private static String readClasspath(String resource) throws IOException {
        String path = resource.startsWith("/") ? resource.substring(1) : resource;
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = DmlIntentLexicon.class.getClassLoader();
        }
        try (InputStream in = loader.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("DML intent lexicon resource not found: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private record Raw(@JsonProperty("lookahead-tokens") int lookaheadTokens,
            @JsonProperty("english-mutative-verbs") List<String> englishMutativeVerbs,
            @JsonProperty("english-ambiguous-verbs") List<String> englishAmbiguousVerbs,
            @JsonProperty("arabic-mutative-verbs") List<String> arabicMutativeVerbs,
            @JsonProperty("preambles") List<String> preambles,
            @JsonProperty("read-intent-nouns") List<String> readIntentNouns,
            @JsonProperty("data-object-nouns") List<String> dataObjectNouns) {
    }
}
