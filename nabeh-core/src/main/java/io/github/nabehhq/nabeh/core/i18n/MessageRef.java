package io.github.nabehhq.nabeh.core.i18n;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable reference to a message catalog key and its named ICU arguments.
 * <p>
 * {@code nabeh-core} emits {@code MessageRef} values instead of formatting localized prose itself, keeping ICU4J out of
 * core while allowing {@code nabeh-spring-boot-starter} to format all messages in one place.
 */
public record MessageRef(String key, Map<String, Object> args) {
    public MessageRef {
        Objects.requireNonNull(key, "key must not be null");
        if (key.isBlank()) {
            throw new IllegalArgumentException("key must not be blank");
        }
        if (args == null || args.isEmpty()) {
            args = Map.of();
        } else {
            args = Collections.unmodifiableMap(new LinkedHashMap<>(args));
        }
    }

    public static MessageRef of(String key) {
        return new MessageRef(key, Map.of());
    }

    public static MessageRef of(String key, Map<String, Object> args) {
        return new MessageRef(key, args);
    }
}
