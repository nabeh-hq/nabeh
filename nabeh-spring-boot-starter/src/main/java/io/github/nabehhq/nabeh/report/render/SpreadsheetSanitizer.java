package io.github.nabehhq.nabeh.report.render;

/**
 * Type-aware spreadsheet formula defense (CWE-1236).
 * <p>
 * Only values that are actually strings are sanitized. A numeric {@code -42} is written raw; a string column whose
 * value is {@code "-42"} is sanitized because Excel may parse it. The sanitizer runs before quoting and never wraps the
 * field in quotes itself.
 */
public final class SpreadsheetSanitizer {

    private SpreadsheetSanitizer() {
    }

    /**
     * Dangerous first characters per CSV formula-injection rules.
     */
    private static final char[] DANGEROUS_FIRST = { '=', '+', '-', '@', '\t', '\r' };

    /**
     * Sanitize a string cell value. Returns the value unchanged unless its first character is dangerous, in which case
     * a {@code '} prefix is prepended so Excel treats it as text.
     */
    public static String sanitizeStringCell(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        char first = value.charAt(0);
        for (char dangerous : DANGEROUS_FIRST) {
            if (first == dangerous) {
                return "'" + value;
            }
        }
        return value;
    }
}
