package io.github.nabehhq.nabeh.core.cache;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic cache key generator for Nabeh queries. Incorporates Tier-1 canonical linguistic normalization, temporal
 * windowing, caller partition key, semantic model fingerprint, and LLM model identifier.
 */
@NullMarked
public final class QueryCacheKey {

    private static final CanonicalQuestionNormalizer DEFAULT_NORMALIZER = new CanonicalQuestionNormalizer();

    private QueryCacheKey() {
    }

    /**
     * Compute a canonical SHA-256 cache key using UTC clock and default identity.
     */
    public static String of(String question, String catalog, String dialect, @Nullable String timezone,
            boolean fastMode) {
        return of(question, catalog, dialect, timezone, fastMode, "host", "default", "unspecified", DEFAULT_NORMALIZER,
                Clock.systemUTC());
    }

    /**
     * Compute a canonical SHA-256 cache key with caller partition, semantic fingerprint, and model ID.
     */
    public static String of(String question, String catalog, String dialect, @Nullable String timezone,
            boolean fastMode, String partitionKey, String semanticFingerprint, String modelId) {
        return of(question, catalog, dialect, timezone, fastMode, partitionKey, semanticFingerprint, modelId,
                DEFAULT_NORMALIZER, Clock.systemUTC());
    }

    /**
     * Compute a canonical SHA-256 cache key using a specific normalizer and clock with default identity.
     */
    public static String of(String question, String catalog, String dialect, @Nullable String timezone,
            boolean fastMode, CanonicalQuestionNormalizer normalizer, Clock clock) {
        return of(question, catalog, dialect, timezone, fastMode, "host", "default", "unspecified", normalizer, clock);
    }

    /**
     * Compute a canonical SHA-256 cache key incorporating all isolation dimensions.
     */
    public static String of(String question, String catalog, String dialect, @Nullable String timezone,
            boolean fastMode, String partitionKey, String semanticFingerprint, String modelId,
            CanonicalQuestionNormalizer normalizer, Clock clock) {
        Objects.requireNonNull(question, "question must not be null");
        Objects.requireNonNull(catalog, "catalog must not be null");
        Objects.requireNonNull(dialect, "dialect must not be null");
        Objects.requireNonNull(partitionKey, "partitionKey must not be null");
        Objects.requireNonNull(semanticFingerprint, "semanticFingerprint must not be null");
        Objects.requireNonNull(modelId, "modelId must not be null");
        Objects.requireNonNull(normalizer, "normalizer must not be null");
        Objects.requireNonNull(clock, "clock must not be null");

        String normalizedQuestion = normalizer.normalize(question, clock);
        String normalizedCatalog = catalog.trim().toLowerCase(Locale.ROOT);
        String normalizedDialect = dialect.trim().toLowerCase(Locale.ROOT);
        String normalizedTimezone = timezone != null ? timezone.trim().toUpperCase(Locale.ROOT) : "UTC";
        String normalizedPartition = partitionKey.trim();
        String normalizedFingerprint = semanticFingerprint.trim();
        String normalizedModel = modelId.trim();

        String raw = String.join("|", normalizedQuestion, normalizedCatalog, normalizedDialect, normalizedTimezone,
                String.valueOf(fastMode), normalizedPartition, normalizedFingerprint, normalizedModel);

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 digest unavailable", e);
        }
    }

    /**
     * Compute a normalized partition key for catalog, dialect, timezone, execution mode, and identity.
     */
    public static String partitionOf(String catalog, String dialect, @Nullable String timezone, boolean fastMode) {
        return partitionOf(catalog, dialect, timezone, fastMode, "host", "default", "unspecified");
    }

    /**
     * Compute an isolated partition key for vector search and namespace isolation.
     */
    public static String partitionOf(String catalog, String dialect, @Nullable String timezone, boolean fastMode,
            String partitionKey, String semanticFingerprint, String modelId) {
        Objects.requireNonNull(catalog, "catalog must not be null");
        Objects.requireNonNull(dialect, "dialect must not be null");
        Objects.requireNonNull(partitionKey, "partitionKey must not be null");
        Objects.requireNonNull(semanticFingerprint, "semanticFingerprint must not be null");
        Objects.requireNonNull(modelId, "modelId must not be null");

        String normalizedCatalog = catalog.trim().toLowerCase(Locale.ROOT);
        String normalizedDialect = dialect.trim().toLowerCase(Locale.ROOT);
        String normalizedTimezone = timezone != null ? timezone.trim().toUpperCase(Locale.ROOT) : "UTC";
        String normalizedPartition = partitionKey.trim();
        String normalizedFingerprint = semanticFingerprint.trim();
        String normalizedModel = modelId.trim();

        return String.join("|", normalizedCatalog, normalizedDialect, normalizedTimezone, String.valueOf(fastMode),
                normalizedPartition, normalizedFingerprint, normalizedModel);
    }
}
