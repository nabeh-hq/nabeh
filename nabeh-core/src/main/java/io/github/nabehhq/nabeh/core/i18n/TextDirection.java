package io.github.nabehhq.nabeh.core.i18n;

import java.util.Locale;

/**
 * Text direction associated with a registered locale.
 */
public enum TextDirection {
    LTR("ltr"), RTL("rtl");

    private final String wireValue;

    TextDirection(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static TextDirection parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("direction must not be blank");
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "ltr" -> LTR;
            case "rtl" -> RTL;
            default ->
                    throw new IllegalArgumentException("Unsupported direction '" + raw + "' (expected 'ltr' or 'rtl')");
        };
    }
}
