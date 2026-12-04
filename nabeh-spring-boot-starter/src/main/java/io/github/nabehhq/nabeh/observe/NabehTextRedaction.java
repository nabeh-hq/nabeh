package io.github.nabehhq.nabeh.observe;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared text rules for statement truncation and log/exception masking. The observation filter and the server export
 * boundary both call these so the two layers agree.
 */
public final class NabehTextRedaction {

    public static final String TRUNCATION_MARKER = "…[truncated]";
    public static final String REDACTED = "[redacted]";
    public static final int MESSAGE_MAX = 2048;
    public static final int STACK_MAX = 16384;

    private static final Pattern QUOTED_LITERAL = Pattern.compile("'(?:''|[^'])*'");
    /**
     * A SQL statement prefix. {@code EXPLAIN} counts only when it introduces a statement ({@code EXPLAIN SELECT},
     * {@code EXPLAIN ANALYZE}), so a warning such as "EXPLAIN inspection failed" is not a statement.
     */
    private static final Pattern STATEMENT = Pattern.compile(
            "(?i)(?:^|[\\s;])(?:EXPLAIN\\s+(?:ANALYZE\\s+)?(?:\\(|WITH\\b|SELECT\\b)|WITH\\b|SELECT\\b|INSERT\\b|UPDATE\\b|DELETE\\b)");

    private NabehTextRedaction() {
    }

    public static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        if (maxLength <= TRUNCATION_MARKER.length()) {
            return TRUNCATION_MARKER;
        }
        return value.substring(0, maxLength - TRUNCATION_MARKER.length()) + TRUNCATION_MARKER;
    }

    public static String maskQuotedLiterals(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return QUOTED_LITERAL.matcher(text).replaceAll("?");
    }

    public static boolean containsSqlStatement(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return STATEMENT.matcher(text).find();
    }

    /**
     * Log body (and a log's {@code exception.message}) when {@code includeStatement} is false: mask quoted literals,
     * then replace the whole text with {@code [redacted]} if a SQL statement remains. The cap is applied after that.
     * When the flag is true, only the cap is applied.
     */
    public static String redactLogText(String text, boolean includeStatement) {
        if (text == null) {
            return null;
        }
        String rewritten = text;
        if (!includeStatement) {
            rewritten = maskQuotedLiterals(rewritten);
            if (containsSqlStatement(rewritten)) {
                rewritten = REDACTED;
            }
        }
        return truncate(rewritten, MESSAGE_MAX);
    }

    public static boolean dataBearingTypeName(String className) {
        if (className == null || className.isBlank()) {
            return false;
        }
        String name = className.toLowerCase(Locale.ROOT);
        return name.contains("sqlexception") || name.startsWith("org.springframework.dao.")
                || name.startsWith("java.sql.") || name.startsWith("org.springframework.ai.");
    }
}
