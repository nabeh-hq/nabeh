package io.github.nabehhq.nabeh.core.i18n;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

/**
 * Minimal resource loader supporting {@code classpath:} and {@code file:} prefixes without Spring.
 * <p>
 * Never globs {@code classpath:} directories (which fails inside Spring Boot nested fat JARs); callers probe exact
 * relative paths derived from {@code locales.json}.
 */
public final class I18nResources {

    public static final String CLASSPATH_PREFIX = "classpath:";
    public static final String FILE_PREFIX = "file:";

    private I18nResources() {
    }

    public static String normalizeLocation(String location) {
        String trimmed = location.trim();
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + "/";
    }

    public static Optional<InputStream> open(String location, String relativePath, @Nullable ClassLoader classLoader) {
        String base = normalizeLocation(location);
        String rel = relativePath.startsWith("/") ? relativePath.substring(1) : relativePath;
        if (base.startsWith(CLASSPATH_PREFIX)) {
            String cpPath = base.substring(CLASSPATH_PREFIX.length()) + rel;
            while (cpPath.startsWith("/")) {
                cpPath = cpPath.substring(1);
            }
            ClassLoader cl = classLoader != null ? classLoader : I18nResources.class.getClassLoader();
            InputStream stream = cl.getResourceAsStream(cpPath);
            if (stream == null && cl != Thread.currentThread().getContextClassLoader()
                    && Thread.currentThread().getContextClassLoader() != null) {
                stream = Thread.currentThread().getContextClassLoader().getResourceAsStream(cpPath);
            }
            return Optional.ofNullable(stream);
        }
        String fileBase = base.startsWith(FILE_PREFIX) ? base.substring(FILE_PREFIX.length()) : base;
        Path path = Path.of(fileBase).resolve(rel).normalize();
        Path root = Path.of(fileBase).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.newInputStream(path));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to open i18n resource " + path, e);
        }
    }

    public static List<String> normalizeLocations(List<String> locations) {
        return locations.stream().filter(s -> s != null && !s.isBlank()).map(I18nResources::normalizeLocation).toList();
    }
}
