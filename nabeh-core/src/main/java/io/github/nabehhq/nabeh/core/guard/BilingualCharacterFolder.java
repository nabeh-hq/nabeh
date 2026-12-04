package io.github.nabehhq.nabeh.core.guard;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared bilingual orthographic folding for English and Arabic text: trims, lowercases, strips Arabic diacritics and
 * tatweel, and folds Alef, Ya, Waw-hamza, and Ta Marbuta variants to canonical forms.
 */
public final class BilingualCharacterFolder {

    private static final Pattern DIACRITICS = Pattern.compile("[\\u064B-\\u065F\\u0670\\u0640\\u06D6-\\u06ED]");

    private BilingualCharacterFolder() {
    }

    /**
     * Folds English case and Arabic orthographic variants without changing token boundaries.
     */
    public static String fold(String value) {
        if (value == null) {
            return "";
        }
        String folded = value.trim().toLowerCase(Locale.ROOT);
        folded = DIACRITICS.matcher(folded).replaceAll("");
        StringBuilder out = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); i++) {
            out.append(foldLetter(folded.charAt(i)));
        }
        return out.toString();
    }

    private static char foldLetter(char ch) {
        return switch (ch) {
            case 'أ', 'إ', 'آ', 'ٱ' -> 'ا';
            case 'ى', 'ئ' -> 'ي';
            case 'ؤ' -> 'و';
            case 'ة' -> 'ه';
            default -> ch;
        };
    }
}
