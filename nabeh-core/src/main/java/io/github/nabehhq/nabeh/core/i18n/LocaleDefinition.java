package io.github.nabehhq.nabeh.core.i18n;

import java.util.Objects;

/**
 * Canonical metadata for a single locale loaded from {@code locales.json}.
 *
 * @param tag
 *            normalized BCP 47 tag (at most 16 characters, e.g. {@code "en"}, {@code "ar"}, {@code "fr-CA"})
 * @param englishName
 *            display name in English
 * @param nativeName
 *            authoritative display name in the locale's own language (e.g. {@code "العربية"})
 * @param direction
 *            text direction ({@link TextDirection#LTR} or {@link TextDirection#RTL})
 * @param formatLocale
 *            normalized BCP 47 tag used for date/number/relative-time formatting (e.g. {@code "en-GB"})
 */
public record LocaleDefinition(String tag, String englishName, String nativeName, TextDirection direction,
        String formatLocale) {
    public LocaleDefinition {
        Objects.requireNonNull(tag, "tag must not be null");
        Objects.requireNonNull(englishName, "englishName must not be null");
        Objects.requireNonNull(nativeName, "nativeName must not be null");
        Objects.requireNonNull(direction, "direction must not be null");
        Objects.requireNonNull(formatLocale, "formatLocale must not be null");
    }
}
