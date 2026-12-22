package io.github.nabehhq.nabeh.core.i18n;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import tools.jackson.databind.json.JsonMapper;

/**
 * Registry of Nabeh locales loaded deterministically from {@code {location}/locales.json}.
 * <p>
 * Later locations may override {@code defaultLocale} and deep-merge duplicate {@code tag} entries per field. Exposed
 * locales are filtered solely by {@code nabeh.i18n.enabled-locales} while all registered locales remain available
 * internally for BCP 47 subtag fallback.
 */
public final class LocaleRegistry {

    public static final String DEFAULT_LOCATION = "classpath:nabeh/i18n/";
    public static final int MAX_TAG_LENGTH = 16;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final List<String> locations;
    private final String defaultLocale;
    private final Map<String, LocaleDefinition> allByTag;
    private final Map<String, LocaleDefinition> enabledByTag;
    private final List<LocaleDefinition> enabledList;

    private LocaleRegistry(List<String> locations, String defaultLocale, Map<String, LocaleDefinition> allByTag,
            Map<String, LocaleDefinition> enabledByTag) {
        this.locations = List.copyOf(locations);
        this.defaultLocale = defaultLocale;
        this.allByTag = Collections.unmodifiableMap(new LinkedHashMap<>(allByTag));
        this.enabledByTag = Collections.unmodifiableMap(new LinkedHashMap<>(enabledByTag));
        this.enabledList = List.copyOf(enabledByTag.values());
    }

    public static LocaleRegistry loadDefault() {
        return load(List.of(DEFAULT_LOCATION), null, List.of());
    }

    public static LocaleRegistry load(List<String> locations, @Nullable String defaultLocaleOverride,
            List<String> enabledLocales) {
        return load(locations, defaultLocaleOverride, enabledLocales, null);
    }

    public static LocaleRegistry load(List<String> locations, @Nullable String defaultLocaleOverride,
            List<String> enabledLocales, @Nullable ClassLoader classLoader) {
        List<String> effectiveLocations = (locations == null || locations.isEmpty()) ? List.of(DEFAULT_LOCATION)
                : I18nResources.normalizeLocations(locations);

        String defaultFromFiles = null;
        Map<String, MutableEntry> merged = new LinkedHashMap<>();
        int loadedFiles = 0;

        for (String location : effectiveLocations) {
            Optional<InputStream> streamOpt = I18nResources.open(location, "locales.json", classLoader);
            if (streamOpt.isEmpty()) {
                continue;
            }
            loadedFiles++;
            RawRegistry raw;
            try (InputStream in = streamOpt.get()) {
                raw = JSON.readValue(in, RawRegistry.class);
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to read locales.json from " + location, e);
            }
            if (raw.defaultLocale() != null && !raw.defaultLocale().isBlank()) {
                defaultFromFiles = requireValidTag(raw.defaultLocale(),
                        "defaultLocale in " + location + "locales.json");
            }
            if (raw.locales() != null) {
                for (RawLocale entry : raw.locales()) {
                    if (entry == null || entry.tag() == null || entry.tag().isBlank()) {
                        throw new IllegalStateException("Locale entry missing 'tag' in " + location + "locales.json");
                    }
                    String tag = requireValidTag(entry.tag(), "tag in " + location + "locales.json");
                    MutableEntry target = merged.computeIfAbsent(tag, MutableEntry::new);
                    if (entry.englishName() != null && !entry.englishName().isBlank()) {
                        target.englishName = entry.englishName().trim();
                    }
                    if (entry.nativeName() != null && !entry.nativeName().isBlank()) {
                        target.nativeName = entry.nativeName().trim();
                    }
                    if (entry.direction() != null && !entry.direction().isBlank()) {
                        target.direction = TextDirection.parse(entry.direction());
                    }
                    if (entry.formatLocale() != null && !entry.formatLocale().isBlank()) {
                        target.formatLocale = requireValidFormatLocale(entry.formatLocale(),
                                "formatLocale for '" + tag + "' in " + location + "locales.json");
                    }
                }
            }
        }

        if (loadedFiles == 0 || merged.isEmpty()) {
            throw new IllegalStateException(
                    "No locales.json entries found in configured nabeh.i18n.locations: " + effectiveLocations);
        }

        Map<String, LocaleDefinition> allByTag = new LinkedHashMap<>();
        for (MutableEntry entry : merged.values()) {
            if (entry.direction == null) {
                throw new IllegalStateException(
                        "Locale '" + entry.tag + "' is missing required 'direction' ('ltr' or 'rtl')");
            }
            String englishName = entry.englishName != null ? entry.englishName : entry.tag;
            String nativeName = entry.nativeName != null ? entry.nativeName : englishName;
            String formatLocale = entry.formatLocale != null ? entry.formatLocale : entry.tag;
            allByTag.put(entry.tag,
                    new LocaleDefinition(entry.tag, englishName, nativeName, entry.direction, formatLocale));
        }

        String resolvedDefault;
        if (defaultLocaleOverride != null && !defaultLocaleOverride.isBlank()) {
            resolvedDefault = requireValidTag(defaultLocaleOverride, "nabeh.i18n.default-locale");
        } else if (defaultFromFiles != null) {
            resolvedDefault = defaultFromFiles;
        } else {
            resolvedDefault = allByTag.containsKey("en") ? "en" : allByTag.keySet().iterator().next();
        }
        if (!allByTag.containsKey(resolvedDefault)) {
            throw new IllegalStateException(
                    "Default locale '" + resolvedDefault + "' is not registered in locales.json: " + allByTag.keySet());
        }

        Map<String, LocaleDefinition> enabledByTag = new LinkedHashMap<>();
        if (enabledLocales == null || enabledLocales.isEmpty()) {
            enabledByTag.putAll(allByTag);
        } else {
            for (String rawTag : enabledLocales) {
                if (rawTag == null || rawTag.isBlank()) {
                    continue;
                }
                String tag = requireValidTag(rawTag, "nabeh.i18n.enabled-locales");
                LocaleDefinition def = allByTag.get(tag);
                if (def == null) {
                    throw new IllegalStateException(
                            "Enabled locale '" + tag + "' is not registered in locales.json: " + allByTag.keySet());
                }
                enabledByTag.put(tag, def);
            }
            if (enabledByTag.isEmpty()) {
                enabledByTag.putAll(allByTag);
            }
        }

        return new LocaleRegistry(effectiveLocations, resolvedDefault, allByTag, enabledByTag);
    }

    /**
     * Normalizes a raw BCP 47 tag (trimming whitespace and replacing {@code '_'} with {@code '-'}). Returns
     * {@code null} for blank or undetermined ({@code "und"}) tags.
     */
    public static @Nullable String normalizeTag(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String candidate = raw.trim().replace('_', '-');
        Locale parsed = Locale.forLanguageTag(candidate);
        if (parsed.getLanguage().isEmpty() || "und".equalsIgnoreCase(parsed.toLanguageTag())) {
            return null;
        }
        return parsed.toLanguageTag();
    }

    /**
     * Returns the normalized tag if it is an enabled locale, otherwise {@code null}. Used to validate
     * {@code AskRequest.locale}, cookies, {@code ?lang=}, and OIDC claims before storage or prompt inclusion.
     */
    public @Nullable String normalizeEnabledTag(@Nullable String raw) {
        String normalized = normalizeTag(raw);
        if (normalized == null || normalized.length() > MAX_TAG_LENGTH) {
            return null;
        }
        return enabledByTag.containsKey(normalized) ? normalized : null;
    }

    /**
     * Resolves an arbitrary BCP 47 tag (e.g. from {@code Accept-Language}) to an enabled locale using subtag reduction
     * ({@code ar-EG} → {@code ar}). Returns {@code null} if no enabled match exists.
     */
    public @Nullable String resolveEnabledTag(@Nullable String raw) {
        String normalized = normalizeTag(raw);
        if (normalized == null) {
            return null;
        }
        String current = normalized;
        while (current != null) {
            if (enabledByTag.containsKey(current)) {
                return current;
            }
            // Case-insensitive match against canonical enabled tags
            for (String enabled : enabledByTag.keySet()) {
                if (enabled.equalsIgnoreCase(current)) {
                    return enabled;
                }
            }
            current = parentSubtag(current);
        }
        return null;
    }

    /**
     * Resolves a locale definition for formatting, reducing subtags and falling back to {@link #defaultLocale()} or the
     * first enabled locale.
     */
    public LocaleDefinition resolve(@Nullable String raw) {
        String normalized = normalizeTag(raw);
        if (normalized != null) {
            String current = normalized;
            while (current != null) {
                LocaleDefinition match = allByTag.get(current);
                if (match != null) {
                    return match;
                }
                current = parentSubtag(current);
            }
        }
        LocaleDefinition def = allByTag.get(defaultLocale);
        if (def != null) {
            return def;
        }
        return enabledList.getFirst();
    }

    /**
     * Builds the ordered, deduplicated fallback chain: {@code requested → base subtags → defaultLocale → en}.
     */
    public List<String> fallbackChain(@Nullable String tag) {
        Set<String> chain = new LinkedHashSet<>();
        String normalized = normalizeTag(tag);
        if (normalized != null) {
            String current = normalized;
            while (current != null) {
                chain.add(current);
                current = parentSubtag(current);
            }
        }
        chain.add(defaultLocale);
        if (allByTag.containsKey("en")) {
            chain.add("en");
        }
        return List.copyOf(chain);
    }

    public List<String> locations() {
        return locations;
    }

    public String defaultLocale() {
        return defaultLocale;
    }

    public List<LocaleDefinition> enabledLocales() {
        return enabledList;
    }

    public Set<String> enabledTags() {
        return enabledByTag.keySet();
    }

    public Map<String, LocaleDefinition> allLocalesByTag() {
        return allByTag;
    }

    public Optional<LocaleDefinition> findEnabled(@Nullable String raw) {
        String tag = normalizeEnabledTag(raw);
        return tag != null ? Optional.ofNullable(enabledByTag.get(tag)) : Optional.empty();
    }

    public Optional<LocaleDefinition> findRegistered(@Nullable String raw) {
        String tag = normalizeTag(raw);
        return tag != null ? Optional.ofNullable(allByTag.get(tag)) : Optional.empty();
    }

    public static @Nullable String parentSubtag(String tag) {
        int lastDash = tag.lastIndexOf('-');
        return lastDash > 0 ? tag.substring(0, lastDash) : null;
    }

    private static String requireValidTag(String raw, String context) {
        String normalized = normalizeTag(raw);
        if (normalized == null) {
            throw new IllegalStateException("Invalid BCP 47 locale tag '" + raw + "' in " + context);
        }
        if (normalized.length() > MAX_TAG_LENGTH) {
            throw new IllegalStateException(
                    "Locale tag '" + normalized + "' exceeds " + MAX_TAG_LENGTH + " chars in " + context);
        }
        return normalized;
    }

    private static String requireValidFormatLocale(String raw, String context) {
        String normalized = normalizeTag(raw);
        if (normalized == null) {
            throw new IllegalStateException("Invalid BCP 47 formatLocale '" + raw + "' in " + context);
        }
        return normalized;
    }

    private static final class MutableEntry {
        final String tag;
        @Nullable
        String englishName;
        @Nullable
        String nativeName;
        @Nullable
        TextDirection direction;
        @Nullable
        String formatLocale;

        MutableEntry(String tag) {
            this.tag = tag;
        }
    }

    private record RawRegistry(@Nullable String defaultLocale, @Nullable List<RawLocale> locales) {
    }

    private record RawLocale(@Nullable String tag, @Nullable String englishName, @Nullable String nativeName,
            @Nullable String direction, @Nullable String formatLocale) {
    }
}
