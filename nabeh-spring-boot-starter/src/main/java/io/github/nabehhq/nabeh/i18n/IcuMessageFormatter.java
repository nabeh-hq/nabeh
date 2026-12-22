package io.github.nabehhq.nabeh.i18n;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import com.ibm.icu.text.MessageFormat;
import com.ibm.icu.text.MessagePattern;
import com.ibm.icu.util.ULocale;

/**
 * Single authoritative ICU MessageFormat 1 formatter for the Nabeh backend.
 * <p>
 * Encapsulates two non-negotiable invariants so callers never repeat or drift on them:
 * <ol>
 * <li>Explicit {@link MessagePattern.ApostropheMode#DOUBLE_OPTIONAL} (so French {@code L'utilisateur} stays literal
 * regardless of ICU4J defaults).</li>
 * <li>Western Arabic / Latin digits ({@code -u-nu-latn}) for {@code #} and data-adjacent numbers while keeping CLDR
 * plural category selection on the message locale (e.g. Arabic {@code zero/one/two/few/many/other}).</li>
 * </ol>
 */
public final class IcuMessageFormatter {

    private static final MessagePattern.ApostropheMode APOSTROPHE_MODE = MessagePattern.ApostropheMode.DOUBLE_OPTIONAL;

    public IcuMessageFormatter() {
    }

    public MessageFormat compile(String pattern, String formatLocale, String pluralLocale) {
        Objects.requireNonNull(pattern, "pattern must not be null");
        ULocale uLocale = effectiveULocale(formatLocale, pluralLocale);
        MessageFormat mf = new MessageFormat("", uLocale);
        mf.applyPattern(pattern, APOSTROPHE_MODE);
        return mf;
    }

    /**
     * Formats using a cached {@link MessageFormat} prototype safely across threads by cloning before formatting. Never
     * call {@link MessageFormat#format} directly on a shared cached prototype.
     */
    public String format(MessageFormat compiled, Map<String, Object> args) {
        Objects.requireNonNull(compiled, "compiled must not be null");
        return formatUnshared(compiled.clone(), args);
    }

    public String format(String pattern, String formatLocale, String pluralLocale, Map<String, Object> args) {
        return formatUnshared(compile(pattern, formatLocale, pluralLocale), args);
    }

    private static String formatUnshared(MessageFormat instance, Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return instance.format(Map.of());
        }
        return instance.format(coerceArgs(args));
    }

    /**
     * Builds an ICU {@link ULocale} with Latin digits ({@code nu-latn}). Preserves {@code formatLocale}'s region (e.g.
     * {@code en-GB}) when it shares a language with {@code pluralLocale}, and switches to {@code pluralLocale} on
     * cross-language fallback so plural categories match the message text.
     */
    static ULocale effectiveULocale(String formatLocale, String pluralLocale) {
        ULocale fmt = parseValidULocale(formatLocale);
        ULocale plural = parseValidULocale(pluralLocale);
        ULocale chosen;
        if (plural == null) {
            chosen = fmt != null ? fmt : ULocale.ENGLISH;
        } else if (fmt != null && fmt.getLanguage().equalsIgnoreCase(plural.getLanguage())) {
            chosen = fmt;
        } else {
            chosen = plural;
        }
        return chosen.setKeywordValue("numbers", "latn");
    }

    private static @Nullable ULocale parseValidULocale(@Nullable String tag) {
        if (tag == null || tag.isBlank()) {
            return null;
        }
        ULocale u = ULocale.forLanguageTag(tag.trim());
        if (u.getLanguage().isEmpty() || "und".equalsIgnoreCase(u.toLanguageTag())) {
            return null;
        }
        return u;
    }

    private static Map<String, Object> coerceArgs(Map<String, Object> args) {
        boolean needsCopy = false;
        for (Object value : args.values()) {
            if (value instanceof Boolean) {
                needsCopy = true;
                break;
            }
        }
        if (!needsCopy) {
            return args;
        }
        Map<String, Object> coerced = new LinkedHashMap<>(args.size());
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            Object v = entry.getValue();
            coerced.put(entry.getKey(), v instanceof Boolean b ? Boolean.toString(b) : v);
        }
        return coerced;
    }
}
