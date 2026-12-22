package io.github.nabehhq.nabeh.core.cache;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.NullMarked;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

/**
 * Normalizes user questions for Tier-1 canonical cache key generation using {@link LanguagePacks} folding, stop words,
 * and relative temporal patterns.
 */
@NullMarked
public class CanonicalQuestionNormalizer {

    private static final Pattern PUNCTUATION_PATTERN = Pattern.compile("[\\p{Punct}\\u060C\\u061B\\u061F\\u06D4]+");

    private final LanguagePacks packs;

    public CanonicalQuestionNormalizer() {
        this(LanguagePacks.loadDefault());
    }

    public CanonicalQuestionNormalizer(LanguagePacks packs) {
        this.packs = Objects.requireNonNull(packs, "packs must not be null");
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
        boolean hasRelativeTime = false;
        for (Pattern pattern : packs.temporalPatterns()) {
            if (pattern.matcher(trimmed).find()) {
                hasRelativeTime = true;
                break;
            }
        }
        String temporalSuffix = hasRelativeTime ? "|temporal:" + LocalDate.now(clock) : "";

        // 2. Pack-driven orthographic folding (case, diacritics, alef/ya/waw/ta-marbuta, host strategies)
        String normalized = packs.fold(trimmed);

        // 3. Punctuation stripping
        normalized = PUNCTUATION_PATTERN.matcher(normalized).replaceAll(" ");

        // 4. Stop-word filtering & sorting for permutation invariance
        String canonicalTokens = Arrays.stream(normalized.split("\\s+")).map(String::trim)
                .filter(token -> !token.isEmpty()).filter(token -> !packs.stopWords().contains(token)).sorted()
                .collect(Collectors.joining(" "));

        return canonicalTokens + temporalSuffix;
    }
}
