package io.github.nabehhq.nabeh.core.continuation;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.guard.BilingualCharacterFolder;

/**
 * Bilingual text normalizer for {@link ContinuationIntentClassifier}. Extends {@link BilingualCharacterFolder} with
 * Arabic-Indic numeral folding and continuation-specific token splitting without modifying DML guard tokenization.
 */
final class ContinuationTextNormalizer {

    private static final Pattern ARABIC_SCRIPT = Pattern.compile("[\\u0600-\\u06FF]");
    private static final Pattern TOKEN_EDGE = Pattern.compile("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$");
    private static final Pattern AL_DIGIT_PREFIX = Pattern.compile("^ال(\\d+)$");

    private ContinuationTextNormalizer() {
    }

    static boolean containsArabicScript(@Nullable String text) {
        return text != null && ARABIC_SCRIPT.matcher(text).find();
    }

    /**
     * Folds English case, Arabic orthography, and Arabic-Indic / Extended Arabic-Indic numerals into ASCII digits.
     */
    static String normalize(String value) {
        String folded = BilingualCharacterFolder.fold(value);
        if (folded.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); i++) {
            char ch = folded.charAt(i);
            if (ch >= '\u0660' && ch <= '\u0669') {
                out.append((char) ('0' + (ch - '\u0660')));
            } else if (ch >= '\u06F0' && ch <= '\u06F9') {
                out.append((char) ('0' + (ch - '\u06F0')));
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /**
     * Tokenizes normalized continuation text, splitting attached {@code ال50} into {@code ["ال", "50"]} and stripping a
     * leading {@code و} conjunction only when the remainder matches {@code commandTokens}.
     */
    static List<String> tokenize(String normalized, Set<String> commandTokens) {
        if (normalized.isBlank()) {
            return List.of();
        }
        String[] parts = normalized.split("\\s+");
        List<String> tokens = new ArrayList<>(parts.length);
        for (String part : parts) {
            String token = TOKEN_EDGE.matcher(part).replaceAll("");
            if (token.isEmpty()) {
                continue;
            }
            Matcher alDigit = AL_DIGIT_PREFIX.matcher(token);
            if (alDigit.matches()) {
                tokens.add("ال");
                tokens.add(alDigit.group(1));
                continue;
            }
            if (token.length() > 1 && token.charAt(0) == 'و' && !commandTokens.contains(token)) {
                String stripped = token.substring(1);
                if (commandTokens.contains(stripped)) {
                    tokens.add(stripped);
                    continue;
                }
            }
            tokens.add(token);
        }
        return List.copyOf(tokens);
    }
}
