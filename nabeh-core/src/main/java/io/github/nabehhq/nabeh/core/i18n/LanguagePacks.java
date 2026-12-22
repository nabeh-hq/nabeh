package io.github.nabehhq.nabeh.core.i18n;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * File-based registry of {@link LanguagePack} records loaded from {@code packs/{tag}/...} and
 * {@code packs/_common/continuation-symbols.yaml} across {@link LocaleRegistry#locations()}.
 * <p>
 * Always loads every registered locale's built-in DML/continuation packs regardless of {@code enabled-locales}, so
 * disabling English in the UI never disables English DML protection.
 */
@NullMarked
public final class LanguagePacks {

    public static final int MAX_PROMPT_RULES_CHARS = 2048;
    private static final int MAX_REGEX_CHARS = 512;
    private static final Pattern NESTED_QUANTIFIER = Pattern
            .compile("\\([^()]*[+*][^()]*\\)[+*]|\\([^()]*\\{\\d+,\\d*\\}[^()]*\\)[+*]");
    private static final Pattern ARABIC_DIACRITICS = Pattern.compile("[\\u064B-\\u065F\\u0670\\u0640\\u06D6-\\u06ED]");
    private static final String REDOS_PROBE = "a".repeat(200) + "!";
    private static final long REDOS_BUDGET_NANOS = 50_000_000L;

    private static final YAMLMapper YAML = YAMLMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();

    private static final Map<String, UnaryOperator<String>> BUILT_IN_FOLD_STRATEGIES = Map.of("default",
            LanguagePacks::foldDefault, "arabic", LanguagePacks::foldArabic);

    private final LocaleRegistry registry;
    private final Map<String, LanguagePack> packsByTag;
    private final Map<String, UnaryOperator<String>> foldStrategies;
    private final ScriptDetector scriptDetector;
    private final int continuationMaxTokens;
    private final Set<String> symbolsNext;
    private final Set<String> symbolsPrev;
    private final List<Integer> digitZeroCodepoints;
    private final List<Pattern> explicitRowLimitPatterns;
    private final List<Pattern> temporalPatterns;
    private final Set<String> stopWords;
    private final List<Pattern> attachedPrefixPatterns;
    private final Set<String> conjunctionPrefixes;

    private LanguagePacks(LocaleRegistry registry, Map<String, LanguagePack> packsByTag,
            Map<String, UnaryOperator<String>> foldStrategies, int continuationMaxTokens, Set<String> symbolsNext,
            Set<String> symbolsPrev) {
        this.registry = registry;
        this.packsByTag = Collections.unmodifiableMap(new LinkedHashMap<>(packsByTag));
        this.foldStrategies = Collections.unmodifiableMap(new LinkedHashMap<>(foldStrategies));
        this.scriptDetector = new ScriptDetector(registry.defaultLocale(), this.packsByTag.values());
        this.continuationMaxTokens = continuationMaxTokens > 0 ? continuationMaxTokens : 10;
        this.symbolsNext = Set.copyOf(symbolsNext);
        this.symbolsPrev = Set.copyOf(symbolsPrev);

        LinkedHashSet<Integer> zeros = new LinkedHashSet<>();
        List<Pattern> rowLimit = new ArrayList<>();
        List<Pattern> temporal = new ArrayList<>();
        LinkedHashSet<String> stops = new LinkedHashSet<>();
        List<Pattern> attached = new ArrayList<>();
        LinkedHashSet<String> conj = new LinkedHashSet<>();
        for (LanguagePack pack : this.packsByTag.values()) {
            zeros.addAll(pack.digitZeroCodepoints());
            for (String p : pack.normalizer().explicitRowLimitPatterns()) {
                rowLimit.add(compileSafePattern(p, pack.tag(), "explicit-row-limit-patterns"));
            }
            for (String p : pack.normalizer().temporalPatterns()) {
                temporal.add(compileSafePattern(p, pack.tag(), "temporal-patterns"));
            }
            for (String w : pack.normalizer().stopWords()) {
                String folded = fold(w);
                if (!folded.isEmpty()) {
                    stops.add(folded);
                }
            }
            for (String p : pack.normalizer().attachedPrefixPatterns()) {
                attached.add(compileSafePattern(p, pack.tag(), "attached-prefix-patterns"));
            }
            String c = pack.normalizer().conjunctionPrefix();
            if (!c.isBlank()) {
                conj.add(fold(c));
            }
        }
        this.digitZeroCodepoints = List.copyOf(zeros);
        this.explicitRowLimitPatterns = List.copyOf(rowLimit);
        this.temporalPatterns = List.copyOf(temporal);
        this.stopWords = Set.copyOf(stops);
        this.attachedPrefixPatterns = List.copyOf(attached);
        this.conjunctionPrefixes = Set.copyOf(conj);
    }

    public static LanguagePacks loadDefault() {
        return load(LocaleRegistry.loadDefault(), Map.of(), null);
    }

    public static LanguagePacks load(LocaleRegistry registry) {
        return load(registry, Map.of(), null);
    }

    public static LanguagePacks load(LocaleRegistry registry, Map<String, UnaryOperator<String>> extraFoldStrategies) {
        return load(registry, extraFoldStrategies, null);
    }

    public static LanguagePacks load(LocaleRegistry registry, Map<String, UnaryOperator<String>> extraFoldStrategies,
            @Nullable ClassLoader classLoader) {
        Objects.requireNonNull(registry, "registry must not be null");
        Map<String, UnaryOperator<String>> strategies = new LinkedHashMap<>(BUILT_IN_FOLD_STRATEGIES);
        if (extraFoldStrategies != null) {
            for (Map.Entry<String, UnaryOperator<String>> entry : extraFoldStrategies.entrySet()) {
                strategies.put(entry.getKey().trim().toLowerCase(Locale.ROOT),
                        Objects.requireNonNull(entry.getValue(), "fold strategy must not be null"));
            }
        }

        int maxTokens = 10;
        LinkedHashSet<String> symbolsNext = new LinkedHashSet<>();
        LinkedHashSet<String> symbolsPrev = new LinkedHashSet<>();
        for (String location : registry.locations()) {
            Optional<String> raw = readText(location, "packs/_common/continuation-symbols.yaml", classLoader);
            if (raw.isEmpty()) {
                continue;
            }
            RawCommonSymbols parsed = parseYaml(raw.get(), RawCommonSymbols.class,
                    location + "packs/_common/continuation-symbols.yaml");
            if (parsed.maxTokens != null && parsed.maxTokens > 0) {
                maxTokens = parsed.maxTokens;
            }
            addNonBlank(symbolsNext, parsed.symbolsNext);
            addNonBlank(symbolsPrev, parsed.symbolsPrev);
        }

        Map<String, LanguagePack> loaded = new LinkedHashMap<>();
        // Always load ALL registered locales (not just enabledLocales) so DML guard stays complete.
        for (String tag : registry.allLocalesByTag().keySet()) {
            String foldStrategy = "default";
            LinkedHashSet<LanguagePack.UnicodeRange> unicodeBlocks = new LinkedHashSet<>();
            LinkedHashSet<Integer> digitZeros = new LinkedHashSet<>();

            LinkedHashSet<String> contPreambles = new LinkedHashSet<>();
            LinkedHashSet<String> contPoliteTails = new LinkedHashSet<>();
            LinkedHashSet<String> contLinkers = new LinkedHashSet<>();
            LinkedHashSet<String> contNextKeywords = new LinkedHashSet<>();
            LinkedHashSet<String> contNextPhrases = new LinkedHashSet<>();
            LinkedHashSet<String> contPrevKeywords = new LinkedHashSet<>();
            LinkedHashSet<String> contPrevPhrases = new LinkedHashSet<>();
            LinkedHashSet<String> contPageNouns = new LinkedHashSet<>();
            LinkedHashSet<String> contFirstModifiers = new LinkedHashSet<>();
            LinkedHashSet<String> contFirstPhrases = new LinkedHashSet<>();
            LinkedHashSet<String> contAllKeywords = new LinkedHashSet<>();
            LinkedHashSet<String> contResultNouns = new LinkedHashSet<>();
            LinkedHashSet<String> contDisqualifiers = new LinkedHashSet<>();

            int dmlLookahead = 6;
            LinkedHashSet<String> dmlMutative = new LinkedHashSet<>();
            LinkedHashSet<String> dmlAmbiguous = new LinkedHashSet<>();
            LinkedHashSet<String> dmlPreambles = new LinkedHashSet<>();
            LinkedHashSet<String> dmlReadIntent = new LinkedHashSet<>();
            LinkedHashSet<String> dmlDataObject = new LinkedHashSet<>();

            LinkedHashSet<String> normStopWords = new LinkedHashSet<>();
            LinkedHashSet<String> normTemporal = new LinkedHashSet<>();
            LinkedHashSet<String> normRowLimit = new LinkedHashSet<>();
            LinkedHashSet<String> normAttached = new LinkedHashSet<>();
            String normConjunction = "";

            String plannerRules = "";
            String answerRules = "";

            String base = "packs/" + tag + "/";
            for (String location : registry.locations()) {
                Optional<String> packYaml = readText(location, base + "pack.yaml", classLoader);
                if (packYaml.isPresent()) {
                    RawPackMeta meta = parseYaml(packYaml.get(), RawPackMeta.class, location + base + "pack.yaml");
                    if (meta.foldStrategy != null && !meta.foldStrategy.isBlank()) {
                        String candidate = meta.foldStrategy.trim().toLowerCase(Locale.ROOT);
                        if (!strategies.containsKey(candidate)) {
                            throw new IllegalStateException(
                                    "Unknown fold-strategy '" + candidate + "' in pack '" + tag + "'");
                        }
                        foldStrategy = candidate;
                    }
                    if (meta.unicodeBlocks != null) {
                        for (RawRange r : meta.unicodeBlocks) {
                            if (r == null || r.start == null || r.end == null) {
                                throw new IllegalStateException("Invalid unicode-blocks entry in pack '" + tag + "'");
                            }
                            unicodeBlocks.add(new LanguagePack.UnicodeRange(parseCodePoint(r.start, tag),
                                    parseCodePoint(r.end, tag)));
                        }
                    }
                    if (meta.digitZeroCodepoints != null) {
                        for (String rawZero : meta.digitZeroCodepoints) {
                            int zero = parseCodePoint(rawZero, tag);
                            if (zero < 0 || zero > Character.MAX_CODE_POINT - 9) {
                                throw new IllegalStateException(
                                        "Invalid digit-zero-codepoints entry in pack '" + tag + "': " + rawZero);
                            }
                            digitZeros.add(zero);
                        }
                    }
                }

                Optional<String> contYaml = readText(location, base + "continuation-lexicon.yaml", classLoader);
                if (contYaml.isPresent()) {
                    RawContinuation raw = parseYaml(contYaml.get(), RawContinuation.class,
                            location + base + "continuation-lexicon.yaml");
                    addNonBlank(contPreambles, raw.preambles);
                    addNonBlank(contPoliteTails, raw.politeTails);
                    addNonBlank(contLinkers, raw.linkers);
                    addNonBlank(contNextKeywords, raw.nextKeywords);
                    addNonBlank(contNextPhrases, raw.nextMultiwordPhrases);
                    addNonBlank(contPrevKeywords, raw.prevKeywords);
                    addNonBlank(contPrevPhrases, raw.prevMultiwordPhrases);
                    addNonBlank(contPageNouns, raw.pageNouns);
                    addNonBlank(contFirstModifiers, raw.firstModifiers);
                    addNonBlank(contFirstPhrases, raw.firstMultiwordPhrases);
                    addNonBlank(contAllKeywords, raw.allKeywords);
                    addNonBlank(contResultNouns, raw.resultNouns);
                    addNonBlank(contDisqualifiers, raw.disqualifierNouns);
                }

                Optional<String> dmlYaml = readText(location, base + "dml-intent-lexicon.yaml", classLoader);
                if (dmlYaml.isPresent()) {
                    RawDml raw = parseYaml(dmlYaml.get(), RawDml.class, location + base + "dml-intent-lexicon.yaml");
                    if (raw.lookaheadTokens != null && raw.lookaheadTokens > 0) {
                        dmlLookahead = Math.max(dmlLookahead, raw.lookaheadTokens);
                    }
                    addNonBlank(dmlMutative, raw.mutativeVerbs);
                    addNonBlank(dmlAmbiguous, raw.ambiguousVerbs);
                    addNonBlank(dmlPreambles, raw.preambles);
                    addNonBlank(dmlReadIntent, raw.readIntentNouns);
                    addNonBlank(dmlDataObject, raw.dataObjectNouns);
                }

                Optional<String> normYaml = readText(location, base + "normalizer.yaml", classLoader);
                if (normYaml.isPresent()) {
                    RawNormalizer raw = parseYaml(normYaml.get(), RawNormalizer.class,
                            location + base + "normalizer.yaml");
                    addNonBlank(normStopWords, raw.stopWords);
                    addNonBlank(normTemporal, raw.temporalPatterns);
                    addNonBlank(normRowLimit, raw.explicitRowLimitPatterns);
                    addNonBlank(normAttached, raw.attachedPrefixPatterns);
                    if (raw.conjunctionPrefix != null && !raw.conjunctionPrefix.isBlank()) {
                        normConjunction = raw.conjunctionPrefix.trim();
                    }
                }

                Optional<String> plannerMd = readText(location, base + "planner-prompt-rules.md", classLoader);
                if (plannerMd.isPresent() && !plannerMd.get().isBlank()) {
                    plannerRules = validatePromptRules(plannerMd.get().trim(), tag, "planner-prompt-rules.md");
                }

                Optional<String> answerMd = readText(location, base + "answer-prompt-rules.md", classLoader);
                if (answerMd.isPresent() && !answerMd.get().isBlank()) {
                    answerRules = validatePromptRules(answerMd.get().trim(), tag, "answer-prompt-rules.md");
                }
            }

            loaded.put(tag, new LanguagePack(tag, foldStrategy, List.copyOf(unicodeBlocks), List.copyOf(digitZeros),
                    new LanguagePack.ContinuationData(List.copyOf(contPreambles), List.copyOf(contPoliteTails),
                            List.copyOf(contLinkers), List.copyOf(contNextKeywords), List.copyOf(contNextPhrases),
                            List.copyOf(contPrevKeywords), List.copyOf(contPrevPhrases), List.copyOf(contPageNouns),
                            List.copyOf(contFirstModifiers), List.copyOf(contFirstPhrases),
                            List.copyOf(contAllKeywords), List.copyOf(contResultNouns), List.copyOf(contDisqualifiers)),
                    new LanguagePack.DmlData(dmlLookahead, List.copyOf(dmlMutative), List.copyOf(dmlAmbiguous),
                            List.copyOf(dmlPreambles), List.copyOf(dmlReadIntent), List.copyOf(dmlDataObject)),
                    new LanguagePack.NormalizerData(List.copyOf(normStopWords), List.copyOf(normTemporal),
                            List.copyOf(normRowLimit), List.copyOf(normAttached), normConjunction),
                    plannerRules, answerRules));
        }

        return new LanguagePacks(registry, loaded, strategies, maxTokens, symbolsNext, symbolsPrev);
    }

    public LocaleRegistry registry() {
        return registry;
    }

    public Collection<LanguagePack> allPacks() {
        return packsByTag.values();
    }

    public Optional<LanguagePack> pack(String tag) {
        String norm = LocaleRegistry.normalizeTag(tag);
        if (norm == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(packsByTag.get(norm));
    }

    public ScriptDetector scriptDetector() {
        return scriptDetector;
    }

    /**
     * Detects the turn language per v0.8: if strictly one non-default script matches {@code text}, returns the resolved
     * enabled tag for that script; otherwise validates and returns {@code requestedLocale} (falling back to the default
     * locale if enabled, or the first enabled locale).
     */
    public String detectLanguage(@Nullable String text, @Nullable String requestedLocale) {
        String scriptTag = scriptDetector.detectSingleNonDefaultScript(text);
        if (scriptTag != null) {
            String enabled = registry.normalizeEnabledTag(scriptTag);
            if (enabled != null) {
                return enabled;
            }
        }
        String resolved = registry.resolveEnabledTag(requestedLocale);
        return resolved != null ? resolved : defaultEnabledTag();
    }

    /**
     * Applies {@code default} folding plus every pack fold strategy needed for the characters present (always running
     * {@code arabic} when registered so mixed lexicons and queries normalize symmetrically).
     */
    public String fold(@Nullable String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        String out = value;
        UnaryOperator<String> def = foldStrategies.getOrDefault("default", LanguagePacks::foldDefault);
        out = def.apply(out);
        Set<String> applied = new LinkedHashSet<>();
        applied.add("default");
        for (LanguagePack pack : packsByTag.values()) {
            String strategyName = pack.foldStrategy();
            if (!applied.add(strategyName)) {
                continue;
            }
            UnaryOperator<String> fn = foldStrategies.get(strategyName);
            if (fn != null) {
                out = fn.apply(out);
            }
        }
        return out;
    }

    /** Folds non-ASCII decimal digits declared by loaded packs' {@code digit-zero-codepoints} to ASCII 0-9. */
    public String foldDigits(@Nullable String value) {
        if (value == null || value.isEmpty() || digitZeroCodepoints.isEmpty()) {
            return value == null ? "" : value;
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            int mapped = cp;
            for (int zero : digitZeroCodepoints) {
                if (cp >= zero && cp <= zero + 9) {
                    mapped = '0' + (cp - zero);
                    break;
                }
            }
            out.appendCodePoint(mapped);
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    public int continuationMaxTokens() {
        return continuationMaxTokens;
    }

    public Set<String> symbolsNext() {
        return symbolsNext;
    }

    public Set<String> symbolsPrev() {
        return symbolsPrev;
    }

    public Set<String> stopWords() {
        return stopWords;
    }

    public List<Pattern> temporalPatterns() {
        return temporalPatterns;
    }

    public List<Pattern> attachedPrefixPatterns() {
        return attachedPrefixPatterns;
    }

    public Set<String> conjunctionPrefixes() {
        return conjunctionPrefixes;
    }

    /** Returns {@code true} if {@code question} matches any loaded pack's explicit row-limit pattern. */
    public boolean hasExplicitRowLimit(@Nullable String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        for (Pattern pattern : explicitRowLimitPatterns) {
            if (pattern.matcher(question).find()) {
                return true;
            }
        }
        return false;
    }

    /** Returns planner prompt rules for {@code questionLanguage} (falling back along registry chain). */
    public String plannerPromptRules(@Nullable String questionLanguage) {
        if (questionLanguage == null || questionLanguage.isBlank()) {
            StringBuilder sb = new StringBuilder();
            for (LanguagePack pack : packsByTag.values()) {
                if (!pack.plannerPromptRules().isBlank()) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(pack.plannerPromptRules());
                }
            }
            return sb.toString();
        }
        for (String tag : registry.fallbackChain(questionLanguage)) {
            LanguagePack pack = packsByTag.get(tag);
            if (pack != null && !pack.plannerPromptRules().isBlank()) {
                return pack.plannerPromptRules();
            }
        }
        return "";
    }

    /** Returns answer synthesis prompt rules for {@code language} (falling back along registry chain). */
    public String answerPromptRules(@Nullable String language) {
        String enabled = registry.resolveEnabledTag(language);
        String resolved = enabled != null ? enabled : defaultEnabledTag();
        for (String tag : registry.fallbackChain(resolved)) {
            LanguagePack pack = packsByTag.get(tag);
            if (pack != null && !pack.answerPromptRules().isBlank()) {
                return pack.answerPromptRules();
            }
        }
        return "";
    }

    private String defaultEnabledTag() {
        return registry.enabledTags().contains(registry.defaultLocale()) ? registry.defaultLocale()
                : registry.enabledLocales().getFirst().tag();
    }

    public static String foldDefault(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }

    public static String foldArabic(String value) {
        String folded = ARABIC_DIACRITICS.matcher(value).replaceAll("");
        StringBuilder out = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); i++) {
            char ch = folded.charAt(i);
            out.append(switch (ch) {
                case 'أ', 'إ', 'آ', 'ٱ' -> 'ا';
                case 'ى', 'ئ' -> 'ي';
                case 'ؤ' -> 'و';
                case 'ة' -> 'ه';
                default -> ch;
            });
        }
        return out.toString();
    }

    private static Pattern compileSafePattern(String regex, String tag, String field) {
        if (regex.length() > MAX_REGEX_CHARS) {
            throw new IllegalStateException(
                    "Regex in pack '" + tag + "' field '" + field + "' exceeds " + MAX_REGEX_CHARS + " chars");
        }
        if (NESTED_QUANTIFIER.matcher(regex).find()) {
            throw new IllegalStateException(
                    "Unsafe nested quantifier regex in pack '" + tag + "' field '" + field + "': " + regex);
        }
        Pattern compiled;
        try {
            compiled = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        } catch (PatternSyntaxException e) {
            throw new IllegalStateException(
                    "Invalid regex in pack '" + tag + "' field '" + field + "': " + e.getMessage(), e);
        }
        long start = System.nanoTime();
        compiled.matcher(REDOS_PROBE).find();
        if (System.nanoTime() - start > REDOS_BUDGET_NANOS) {
            throw new IllegalStateException(
                    "Regex in pack '" + tag + "' field '" + field + "' failed ReDoS smoke check");
        }
        return compiled;
    }

    private static String validatePromptRules(String content, String tag, String file) {
        if (content.length() > MAX_PROMPT_RULES_CHARS) {
            throw new IllegalStateException("Prompt rules file '" + file + "' in pack '" + tag + "' exceeds "
                    + MAX_PROMPT_RULES_CHARS + " characters (" + content.length() + ")");
        }
        return content;
    }

    private static Optional<String> readText(String location, String relativePath, @Nullable ClassLoader classLoader) {
        Optional<InputStream> streamOpt = I18nResources.open(location, relativePath, classLoader);
        if (streamOpt.isEmpty()) {
            return Optional.empty();
        }
        try (InputStream in = streamOpt.get()) {
            return Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + relativePath + " from " + location, e);
        }
    }

    private static <T> T parseYaml(String yaml, Class<T> type, String source) {
        try {
            T parsed = YAML.readValue(yaml, type);
            if (parsed == null) {
                throw new IllegalStateException("Empty YAML resource: " + source);
            }
            return parsed;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse YAML at " + source + ": " + e.getMessage(), e);
        }
    }

    private static int parseCodePoint(@Nullable String raw, String tag) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("Blank code point in pack '" + tag + "'");
        }
        String s = raw.trim();
        try {
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return Integer.parseInt(s.substring(2), 16);
            }
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Invalid code point '" + raw + "' in pack '" + tag + "'", e);
        }
    }

    private static void addNonBlank(Set<String> target, @Nullable List<String> values) {
        if (values == null) {
            return;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                target.add(v.trim());
            }
        }
    }

    private record RawCommonSymbols(@JsonProperty("max-tokens") @Nullable Integer maxTokens,
            @JsonProperty("symbols-next") @Nullable List<String> symbolsNext,
            @JsonProperty("symbols-prev") @Nullable List<String> symbolsPrev) {
    }

    private record RawPackMeta(@JsonProperty("tag") @Nullable String tag,
            @JsonProperty("fold-strategy") @Nullable String foldStrategy,
            @JsonProperty("unicode-blocks") @Nullable List<RawRange> unicodeBlocks,
            @JsonProperty("digit-zero-codepoints") @Nullable List<String> digitZeroCodepoints) {
    }

    private record RawRange(@JsonProperty("start") @Nullable String start, @JsonProperty("end") @Nullable String end) {
    }

    private record RawContinuation(@JsonProperty("preambles") @Nullable List<String> preambles,
            @JsonProperty("polite-tails") @Nullable List<String> politeTails,
            @JsonProperty("linkers") @Nullable List<String> linkers,
            @JsonProperty("next-keywords") @Nullable List<String> nextKeywords,
            @JsonProperty("next-multiword-phrases") @Nullable List<String> nextMultiwordPhrases,
            @JsonProperty("prev-keywords") @Nullable List<String> prevKeywords,
            @JsonProperty("prev-multiword-phrases") @Nullable List<String> prevMultiwordPhrases,
            @JsonProperty("page-nouns") @Nullable List<String> pageNouns,
            @JsonProperty("first-modifiers") @Nullable List<String> firstModifiers,
            @JsonProperty("first-multiword-phrases") @Nullable List<String> firstMultiwordPhrases,
            @JsonProperty("all-keywords") @Nullable List<String> allKeywords,
            @JsonProperty("result-nouns") @Nullable List<String> resultNouns,
            @JsonProperty("disqualifier-nouns") @Nullable List<String> disqualifierNouns) {
    }

    private record RawDml(@JsonProperty("lookahead-tokens") @Nullable Integer lookaheadTokens,
            @JsonProperty("mutative-verbs") @Nullable List<String> mutativeVerbs,
            @JsonProperty("ambiguous-verbs") @Nullable List<String> ambiguousVerbs,
            @JsonProperty("preambles") @Nullable List<String> preambles,
            @JsonProperty("read-intent-nouns") @Nullable List<String> readIntentNouns,
            @JsonProperty("data-object-nouns") @Nullable List<String> dataObjectNouns) {
    }

    private record RawNormalizer(@JsonProperty("stop-words") @Nullable List<String> stopWords,
            @JsonProperty("temporal-patterns") @Nullable List<String> temporalPatterns,
            @JsonProperty("explicit-row-limit-patterns") @Nullable List<String> explicitRowLimitPatterns,
            @JsonProperty("attached-prefix-patterns") @Nullable List<String> attachedPrefixPatterns,
            @JsonProperty("conjunction-prefix") @Nullable String conjunctionPrefix) {
    }
}
