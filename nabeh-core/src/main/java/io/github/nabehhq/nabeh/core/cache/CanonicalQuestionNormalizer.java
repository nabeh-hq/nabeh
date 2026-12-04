package io.github.nabehhq.nabeh.core.cache;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.NullMarked;

/**
 * Normalizes user questions for Tier-1 canonical cache key generation.
 * <p>
 * Handles bilingual (English and Arabic) normalization:
 * <ul>
 * <li>Punctuation stripping (ASCII and Arabic punctuation)</li>
 * <li>Case insensitivity and whitespace normalization</li>
 * <li>Full Arabic orthographic normalization (diacritics/tashkeel, tatweel, Alef forms, Taa Marbuta, Alef Maksura)</li>
 * <li>Conversational wrapper and stop-word stripping (preserving aggregation keywords)</li>
 * <li>Token permutation invariance via alphabetical sorting</li>
 * <li>Relative temporal window bucketing to avoid stale cache hits across day boundaries</li>
 * </ul>
 */
@NullMarked
public class CanonicalQuestionNormalizer {

    private static final Pattern PUNCTUATION_PATTERN = Pattern.compile("[\\p{Punct}\\u060C\\u061B\\u061F\\u06D4]+");
    private static final Pattern TASHKEEL_PATTERN = Pattern.compile("[\\u064B-\\u065F\\u0670]");
    private static final Pattern TATWEEL_PATTERN = Pattern.compile("\\u0640");
    private static final Pattern ALEF_VARIANTS_PATTERN = Pattern.compile("[إأآٱ]");

    private static final Pattern RELATIVE_TEMPORAL_PATTERN = Pattern.compile(
            "\\b(today|yesterday|tomorrow|this\\s+(week|month|year)|last\\s+(week|month|year))\\b|"
                    + "(اليوم|امس|أمس|غدا|غداً|هذا\\s+(الاسبوع|الأسبوع|الشهر|العام)|هذه\\s+السنة|(الاسبوع|الأسبوع|الشهر)\\s+الماضي)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Set<String> STOP_WORDS = Set.of(
            // English conversational and prepositions/articles
            "please", "can", "could", "you", "me", "tell", "show", "give", "find", "get", "list", "display", "the", "a",
            "an", "of", "in", "on", "at", "to", "for", "all", "is", "are", "what",

            // Arabic conversational and prepositions/particles
            "من", "فضلك", "لو", "سمحت", "رجاء", "ارجو", "ممكن", "اعرض", "اظهر", "هات", "اديني", "لي", "ما", "هي", "هو",
            "في", "الي", "علي", "عن", "مع", "كل", "جميع", "قائمه", "قائمة", "اريد", "عايز");

    public CanonicalQuestionNormalizer() {
    }

    /**
     * Normalizes the question using the system UTC clock.
     */
    public String normalize(String question) {
        return normalize(question, Clock.systemUTC());
    }

    /**
     * Normalizes the question using the provided clock for temporal windowing.
     */
    public String normalize(String question, Clock clock) {
        Objects.requireNonNull(question, "question must not be null");
        Objects.requireNonNull(clock, "clock must not be null");

        String trimmed = question.trim();
        if (trimmed.isEmpty()) {
            return "";
        }

        // 1. Detect relative temporal references before stripping words
        boolean hasRelativeTime = RELATIVE_TEMPORAL_PATTERN.matcher(trimmed).find();
        String temporalSuffix = hasRelativeTime ? "|temporal:" + LocalDate.now(clock) : "";

        // 2. Arabic orthography normalization
        String normalized = TASHKEEL_PATTERN.matcher(trimmed).replaceAll("");
        normalized = TATWEEL_PATTERN.matcher(normalized).replaceAll("");
        normalized = ALEF_VARIANTS_PATTERN.matcher(normalized).replaceAll("ا");
        normalized = normalized.replace('ة', 'ه');
        normalized = normalized.replace('ى', 'ي');

        // 3. Punctuation stripping
        normalized = PUNCTUATION_PATTERN.matcher(normalized).replaceAll(" ");

        // 4. Case normalization & whitespace splitting
        normalized = normalized.toLowerCase(Locale.ROOT);
        String[] rawTokens = normalized.split("\\s+");

        // 5. Stop-word filtering & sorting for permutation invariance
        String canonicalTokens = Arrays.stream(rawTokens).map(String::trim).filter(token -> !token.isEmpty())
                .filter(token -> !STOP_WORDS.contains(token)).sorted().collect(Collectors.joining(" "));

        return canonicalTokens + temporalSuffix;
    }
}
