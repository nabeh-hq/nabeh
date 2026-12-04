package io.github.nabehhq.nabeh.report.storage;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pluggable report storage. Local filesystem and S3 implementations ship in v1.
 * <p>
 * Keys are opaque, storage-safe identifiers. Raw actor ids must never appear in object keys; the service hashes
 * {@code tenant|actor}.
 */
public interface ReportStorage {

    /**
     * Storage key validation pattern shared by all implementations.
     */
    Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9/_-]+\\.(csv|xlsx)$");

    /**
     * Open a sink for the given key. The key must be storage-safe (validated by the implementation). A sink that is
     * closed without {@link ReportSink#commit()} must leave no object behind.
     */
    ReportSink openSink(String key, String contentType, long maxBytes) throws IOException;

    /**
     * Open a read stream for download.
     */
    InputStream openStream(String key) throws IOException;

    /**
     * Delete the stored object. Deleting a missing object is not an error.
     */
    void delete(String key) throws IOException;

    /**
     * Optionally return a presigned GET URL for the object.
     */
    Optional<String> presignedGetUrl(String key, Duration ttl, String filename);

    /**
     * Whether presigned URLs are supported by this backend.
     */
    boolean supportsPresignedUrls();

    /**
     * Housekeeping hook called once at startup. Local storage removes stale {@code .part} files; S3 has nothing to do
     * (bucket lifecycle rules are the backstop).
     */
    default void cleanupOrphans() throws IOException {
    }
}
