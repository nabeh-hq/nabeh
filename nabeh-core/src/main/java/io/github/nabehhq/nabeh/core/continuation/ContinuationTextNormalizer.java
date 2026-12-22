package io.github.nabehhq.nabeh.core.continuation;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

/**
 * Language-pack-driven text normalizer for {@link ContinuationIntentClassifier}. Applies pack folding, non-ASCII digit
 * folding, and continuation-specific attached-prefix / conjunction splitting without altering DML guard tokenization.
 */
final class ContinuationTextNormalizer {

    private static final Pattern TOKEN_EDGE = Pattern.compile("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$");

    private ContinuationTextNormalizer() {
    }

    static String normalize(String value, LanguagePacks packs) {
        String folded = packs.fold(value);
        if (folded.isEmpty()) {
            return "";
        }
        return packs.foldDigits(folded);
    }

    static List<String> tokenize(String normalized, Set<String> commandTokens, LanguagePacks packs) {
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
            if (trySplitAttachedPrefix(token, tokens, packs)) {
                continue;
            }
            String stripped = tryStripConjunction(token, commandTokens, packs);
            tokens.add(stripped != null ? stripped : token);
        }
        return List.copyOf(tokens);
    }

    private static boolean trySplitAttachedPrefix(String token, List<String> tokens, LanguagePacks packs) {
        for (Pattern pattern : packs.attachedPrefixPatterns()) {
            Matcher m = pattern.matcher(token);
            if (m.matches() && m.groupCount() >= 1) {
                String tail = m.group(1);
                int idx = token.length() - tail.length();
                if (idx > 0) {
                    tokens.add(token.substring(0, idx));
                    tokens.add(tail);
                    return true;
                }
            }
        }
        return false;
    }

    private static String tryStripConjunction(String token, Set<String> commandTokens, LanguagePacks packs) {
        if (commandTokens.contains(token)) {
            return null;
        }
        for (String prefix : packs.conjunctionPrefixes()) {
            if (!prefix.isEmpty() && token.length() > prefix.length() && token.startsWith(prefix)) {
                String remainder = token.substring(prefix.length());
                if (commandTokens.contains(remainder)) {
                    return remainder;
                }
            }
        }
        return null;
    }
}
