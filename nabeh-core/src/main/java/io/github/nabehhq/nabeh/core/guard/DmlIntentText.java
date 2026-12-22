package io.github.nabehhq.nabeh.core.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;

/**
 * Shared normalization for DML intent lexicon entries and user questions using {@link LanguagePacks#fold(String)}.
 */
final class DmlIntentText {

    private static final Pattern TOKEN_EDGE = Pattern.compile("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$");

    private DmlIntentText() {
    }

    static String normalize(String value, LanguagePacks packs) {
        return packs.fold(value);
    }

    static List<String> tokens(String normalized) {
        if (normalized.isBlank()) {
            return List.of();
        }
        String[] parts = normalized.split("\\s+");
        List<String> tokens = new ArrayList<>(parts.length);
        for (String part : parts) {
            String token = TOKEN_EDGE.matcher(part).replaceAll("");
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }
}
