package io.github.nabehhq.nabeh.report.storage;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Optional;
import java.util.stream.Stream;

import io.github.nabehhq.nabeh.api.ReportByteLimitExceededException;

/**
 * Local filesystem storage. Writes to {@code <key>.part} and atomically moves on commit. Single-node only; does not
 * survive pod rescheduling.
 */
public class LocalReportStorage implements ReportStorage {

    private static final String PART_SUFFIX = ".part";

    private final Path root;

    public LocalReportStorage(String localPath) {
        this.root = Path.of(localPath).toAbsolutePath().normalize();
    }

    @Override
    public ReportSink openSink(String key, String contentType, long maxBytes) throws IOException {
        validateKey(key);
        Path part = partPath(key);
        Path parent = part.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        return new LocalReportSink(part, targetPath(key), maxBytes);
    }

    @Override
    public InputStream openStream(String key) throws IOException {
        Path file = resolve(key);
        if (!Files.isReadable(file)) {
            throw new IOException("Report object not found: " + key);
        }
        return Files.newInputStream(file);
    }

    @Override
    public void delete(String key) throws IOException {
        Path file = resolve(key);
        if (Files.exists(file)) {
            Files.delete(file);
        }
        Path part = partPath(key);
        if (Files.exists(part)) {
            Files.delete(part);
        }
    }

    @Override
    public Optional<String> presignedGetUrl(String key, Duration ttl, String filename) {
        return Optional.empty();
    }

    @Override
    public boolean supportsPresignedUrls() {
        return false;
    }

    @Override
    public void cleanupOrphans() throws IOException {
        if (!Files.isDirectory(root)) {
            Files.createDirectories(root);
            return;
        }
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(PART_SUFFIX))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // A live worker owns it; the TTL sweep retries later.
                        }
                    });
        }
    }

    /**
     * Verify that the configured root exists and is writable so startup fails early with an actionable message instead
     * of failing every report at runtime.
     */
    public void verifyWritable() throws IOException {
        Files.createDirectories(root);
        if (!Files.isWritable(root)) {
            throw new IOException("Report storage root is not writable: " + root);
        }
    }

    public Path root() {
        return root;
    }

    private Path resolve(String key) {
        validateKey(key);
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root)) {
            throw new SecurityException("Path traversal rejected: " + key);
        }
        return file;
    }

    private void validateKey(String key) {
        if (key == null || !ReportStorage.KEY_PATTERN.matcher(key).matches()) {
            throw new SecurityException("Invalid storage key: " + key);
        }
    }

    private Path targetPath(String key) {
        return resolve(key);
    }

    private Path partPath(String key) {
        Path target = resolve(key);
        return target.resolveSibling(target.getFileName() + PART_SUFFIX).normalize();
    }

    /**
     * Sink for local storage. Commits via atomic move; close without commit deletes the part file. Counts bytes and
     * throws {@link ReportByteLimitExceededException} before the cap is crossed.
     */
    private static class LocalReportSink implements ReportSink {
        private final Path part;
        private final Path target;
        private final long maxBytes;
        private final OutputStream out;
        private long bytesWritten;
        private boolean committed;
        private boolean closed;

        LocalReportSink(Path part, Path target, long maxBytes) throws IOException {
            this.part = part;
            this.target = target;
            this.maxBytes = maxBytes;
            this.out = new BufferedOutputStream(Files.newOutputStream(part));
        }

        @Override
        public OutputStream out() {
            return new CountingOutputStream(out);
        }

        @Override
        public long bytesWritten() {
            return bytesWritten;
        }

        @Override
        public void commit() throws IOException {
            if (committed) {
                return;
            }
            out.close();
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            committed = true;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            if (committed) {
                return;
            }
            try {
                out.close();
            } finally {
                try {
                    Files.deleteIfExists(part);
                } catch (IOException ignored) {
                }
            }
        }

        private class CountingOutputStream extends OutputStream {
            private final OutputStream delegate;

            CountingOutputStream(OutputStream delegate) {
                this.delegate = delegate;
            }

            @Override
            public void write(int b) throws IOException {
                checkCap(1);
                delegate.write(b);
                bytesWritten++;
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                checkCap(len);
                delegate.write(b, off, len);
                bytesWritten += len;
            }

            @Override
            public void flush() throws IOException {
                delegate.flush();
            }

            @Override
            public void close() throws IOException {
                // Do not close the underlying stream: the sink owns it and needs it
                // open for commit() after the renderer returns.
                delegate.flush();
            }

            private void checkCap(int len) throws IOException {
                if (maxBytes > 0 && bytesWritten + len > maxBytes) {
                    throw new ReportByteLimitExceededException(maxBytes, bytesWritten + len);
                }
            }
        }
    }
}
