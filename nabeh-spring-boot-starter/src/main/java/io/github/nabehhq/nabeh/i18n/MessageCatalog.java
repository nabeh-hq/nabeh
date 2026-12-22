package io.github.nabehhq.nabeh.i18n;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;

import com.ibm.icu.text.MessageFormat;

import io.github.nabehhq.nabeh.core.i18n.I18nResources;
import io.github.nabehhq.nabeh.core.i18n.LocaleDefinition;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.core.i18n.MessageRef;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared backend message catalog backed by canonical {@code messages/{tag}.json} files and one
 * {@link IcuMessageFormatter}.
 * <p>
 * Pre-computes merged nested JSON bytes and SHA-256 {@code ETag}s at startup for enabled locales so
 * {@link NabehI18nController} serves zero-serialization responses.
 */
public final class MessageCatalog {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final LocaleRegistry registry;
    private final IcuMessageFormatter formatter;
    private final Map<String, Map<String, String>> rawFlattenedByTag;
    private final Map<String, Map<String, String>> mergedFlattenedByTag;
    private final Map<String, PrecomputedPayload> payloadsByEnabledTag;
    private final PrecomputedPayload localesPayload;
    // Cached instances are never formatted directly; IcuMessageFormatter clones per call.
    private final ConcurrentHashMap<CacheKey, MessageFormat> compiledCache = new ConcurrentHashMap<>();

    public record PrecomputedPayload(byte[] jsonBytes, String eTag) {
    }

    private record CacheKey(String tag, String key) {
    }

    private MessageCatalog(LocaleRegistry registry, IcuMessageFormatter formatter,
            Map<String, Map<String, String>> rawFlattenedByTag, Map<String, Map<String, String>> mergedFlattenedByTag,
            Map<String, PrecomputedPayload> payloadsByEnabledTag, PrecomputedPayload localesPayload) {
        this.registry = registry;
        this.formatter = formatter;
        this.rawFlattenedByTag = rawFlattenedByTag;
        this.mergedFlattenedByTag = mergedFlattenedByTag;
        this.payloadsByEnabledTag = payloadsByEnabledTag;
        this.localesPayload = localesPayload;
    }

    public static MessageCatalog loadDefault() {
        return load(LocaleRegistry.loadDefault(), new IcuMessageFormatter());
    }

    public static MessageCatalog load(LocaleRegistry registry, IcuMessageFormatter formatter) {
        return load(registry, formatter, null);
    }

    public static MessageCatalog load(LocaleRegistry registry, IcuMessageFormatter formatter,
            @Nullable ClassLoader classLoader) {
        Objects.requireNonNull(registry, "registry must not be null");
        Objects.requireNonNull(formatter, "formatter must not be null");

        Map<String, Map<String, String>> rawFlattened = new LinkedHashMap<>();
        for (String tag : registry.allLocalesByTag().keySet()) {
            Map<String, String> flat = new LinkedHashMap<>();
            for (String location : registry.locations()) {
                Optional<InputStream> streamOpt = I18nResources.open(location, "messages/" + tag + ".json",
                        classLoader);
                if (streamOpt.isEmpty()) {
                    continue;
                }
                Map<String, Object> tree;
                try (InputStream in = streamOpt.get()) {
                    tree = JSON.readValue(in, new TypeReference<>() {
                    });
                } catch (IOException e) {
                    throw new UncheckedIOException("Failed to read messages/" + tag + ".json from " + location, e);
                }
                if (tree != null) {
                    flatten("", tree, flat, location + "messages/" + tag + ".json");
                }
            }
            if (!flat.isEmpty()) {
                rawFlattened.put(tag, Collections.unmodifiableMap(flat));
            }
        }

        Map<String, Map<String, String>> mergedFlattened = new LinkedHashMap<>();
        for (String tag : registry.allLocalesByTag().keySet()) {
            Map<String, String> merged = new LinkedHashMap<>();
            List<String> chain = registry.fallbackChain(tag);
            // Apply lowest-priority fallback first so requested tag wins
            for (int i = chain.size() - 1; i >= 0; i--) {
                Map<String, String> layer = rawFlattened.get(chain.get(i));
                if (layer != null) {
                    merged.putAll(layer);
                }
            }
            mergedFlattened.put(tag, Collections.unmodifiableMap(merged));
        }

        Map<String, PrecomputedPayload> payloads = new LinkedHashMap<>();
        for (LocaleDefinition def : registry.enabledLocales()) {
            Map<String, String> merged = mergedFlattened.getOrDefault(def.tag(), Map.of());
            Map<String, Object> nested = unflatten(merged);
            byte[] bytes = JSON.writeValueAsBytes(nested);
            payloads.put(def.tag(), new PrecomputedPayload(bytes, sha256ETag(bytes)));
        }

        Map<String, Object> localesBody = new LinkedHashMap<>();
        String exposedDefault = registry.enabledTags().contains(registry.defaultLocale()) ? registry.defaultLocale()
                : registry.enabledLocales().getFirst().tag();
        localesBody.put("defaultLocale", exposedDefault);
        localesBody.put("locales", registry.enabledLocales().stream().map(def -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("tag", def.tag());
            item.put("englishName", def.englishName());
            item.put("nativeName", def.nativeName());
            item.put("direction", def.direction().wireValue());
            item.put("formatLocale", def.formatLocale());
            return item;
        }).toList());
        byte[] localesBytes = JSON.writeValueAsBytes(localesBody);
        PrecomputedPayload localesPayload = new PrecomputedPayload(localesBytes, sha256ETag(localesBytes));

        return new MessageCatalog(registry, formatter, Collections.unmodifiableMap(rawFlattened),
                Collections.unmodifiableMap(mergedFlattened), Collections.unmodifiableMap(payloads), localesPayload);
    }

    public LocaleRegistry registry() {
        return registry;
    }

    public IcuMessageFormatter formatter() {
        return formatter;
    }

    public String format(@Nullable String tag, MessageRef ref) {
        Objects.requireNonNull(ref, "ref must not be null");
        return format(tag, ref.key(), ref.args());
    }

    public String format(@Nullable String tag, String key) {
        return format(tag, key, Map.of());
    }

    public String format(@Nullable String tag, String key, Map<String, Object> args) {
        Objects.requireNonNull(key, "key must not be null");
        LocaleDefinition def = registry.resolve(tag);
        String pattern = resolvePattern(def.tag(), key);
        if (pattern == null) {
            return key;
        }
        String pluralLocale = findOwnerTag(def.tag(), key);
        MessageFormat compiled = compiledCache.computeIfAbsent(new CacheKey(def.tag(), key),
                k -> formatter.compile(pattern, def.formatLocale(), pluralLocale));
        return formatter.format(compiled, args == null ? Map.of() : args);
    }

    public Map<String, String> rawMessages(String tag) {
        return rawFlattenedByTag.getOrDefault(tag, Map.of());
    }

    public Map<String, String> mergedMessages(String tag) {
        return mergedFlattenedByTag.getOrDefault(tag, Map.of());
    }

    public Optional<PrecomputedPayload> messagesPayload(String enabledTag) {
        return Optional.ofNullable(payloadsByEnabledTag.get(enabledTag));
    }

    public PrecomputedPayload localesPayload() {
        return localesPayload;
    }

    private @Nullable String resolvePattern(String resolvedTag, String key) {
        Map<String, String> merged = mergedFlattenedByTag.get(resolvedTag);
        if (merged != null && merged.containsKey(key)) {
            return merged.get(key);
        }
        for (String candidate : registry.fallbackChain(resolvedTag)) {
            Map<String, String> layer = rawFlattenedByTag.get(candidate);
            if (layer != null && layer.containsKey(key)) {
                return layer.get(key);
            }
        }
        return null;
    }

    private String findOwnerTag(String resolvedTag, String key) {
        for (String candidate : registry.fallbackChain(resolvedTag)) {
            Map<String, String> layer = rawFlattenedByTag.get(candidate);
            if (layer != null && layer.containsKey(key)) {
                return candidate;
            }
        }
        return resolvedTag;
    }

    @SuppressWarnings("unchecked")
    private static void flatten(String prefix, Map<String, Object> node, Map<String, String> out, String source) {
        for (Map.Entry<String, Object> entry : node.entrySet()) {
            String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> child) {
                flatten(key, (Map<String, Object>) child, out, source);
            } else if (value instanceof String str) {
                out.put(key, str);
            } else {
                throw new IllegalStateException(
                        "Message value for key '" + key + "' in " + source + " must be a string or nested object");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> unflatten(Map<String, String> flat) {
        Map<String, Object> root = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : flat.entrySet()) {
            String[] parts = entry.getKey().split("\\.");
            Map<String, Object> cursor = root;
            for (int i = 0; i < parts.length - 1; i++) {
                Object existing = cursor.get(parts[i]);
                if (existing instanceof Map<?, ?> map) {
                    cursor = (Map<String, Object>) map;
                } else {
                    Map<String, Object> child = new LinkedHashMap<>();
                    cursor.put(parts[i], child);
                    cursor = child;
                }
            }
            cursor.put(parts[parts.length - 1], entry.getValue());
        }
        return root;
    }

    private static String sha256ETag(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            return "\"" + HexFormat.of().formatHex(digest, 0, 16) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String utf8(PrecomputedPayload payload) {
        return new String(payload.jsonBytes(), StandardCharsets.UTF_8);
    }
}
