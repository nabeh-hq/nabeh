package io.github.nabehhq.nabeh.report.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportByteLimitExceededException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

/**
 * S3 report storage. Preallocates a 5 MiB part buffer; streams below 5 MiB use a single {@code PutObject}, larger
 * streams use multipart with every non-final part at least 5 MiB. {@code close()} without {@link #commit()} aborts the
 * upload.
 */
public class S3ReportStorage implements ReportStorage {

    private static final long MIN_PART_SIZE = 5_242_880L; // 5 MiB

    private final S3Client s3;
    private final @Nullable S3Presigner presigner;
    private final String bucket;
    private final String prefix;
    private final boolean presigned;
    private final Duration presignedTtl;
    private final @Nullable String serverSideEncryption;

    public S3ReportStorage(S3Client s3, @Nullable S3Presigner presigner, String bucket, @Nullable String prefix,
            boolean presigned, @Nullable String sse, Duration presignedTtl) {
        this.s3 = s3;
        this.presigner = presigner;
        this.bucket = bucket;
        this.prefix = prefix == null || prefix.isBlank() ? "reports/" : prefix;
        this.presigned = presigned;
        this.presignedTtl = presignedTtl;
        this.serverSideEncryption = normalizeSse(sse);
    }

    @Override
    public ReportSink openSink(String key, String contentType, long maxBytes) throws IOException {
        validateKey(key);
        return new S3ReportSink(keyWithPrefix(key), contentType, maxBytes);
    }

    @Override
    public InputStream openStream(String key) throws IOException {
        validateKey(key);
        try {
            return s3.getObject(GetObjectRequest.builder().bucket(bucket).key(keyWithPrefix(key)).build());
        } catch (NoSuchKeyException e) {
            throw new IOException("Report object not found: " + key, e);
        } catch (SdkException e) {
            throw new IOException("Failed to read report object: " + key, e);
        }
    }

    @Override
    public void delete(String key) throws IOException {
        validateKey(key);
        try {
            s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(keyWithPrefix(key)).build());
        } catch (SdkException e) {
            throw new IOException("Failed to delete report object: " + key, e);
        }
    }

    @Override
    public Optional<String> presignedGetUrl(String key, Duration ttl, String filename) {
        if (!supportsPresignedUrls()) {
            return Optional.empty();
        }
        validateKey(key);
        try {
            GetObjectRequest getObjectRequest = GetObjectRequest.builder().bucket(bucket).key(keyWithPrefix(key))
                    .responseContentDisposition("attachment; filename=\"" + sanitizeFilename(filename) + "\"")
                    .responseContentType(contentTypeFor(key)).build();
            GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                    .getObjectRequest(getObjectRequest).signatureDuration(ttl).build();
            PresignedGetObjectRequest presignedRequest = presigner.presignGetObject(presignRequest);
            return Optional.of(presignedRequest.url().toString());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    @Override
    public boolean supportsPresignedUrls() {
        return presigned && presigner != null;
    }

    private String keyWithPrefix(String key) {
        return prefix.endsWith("/") ? prefix + key : prefix + "/" + key;
    }

    private static String contentTypeFor(String key) {
        if (key.endsWith(".xlsx")) {
            return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        }
        return "text/csv; charset=utf-8";
    }

    private static String sanitizeFilename(String filename) {
        if (filename == null) {
            return "report";
        }
        return filename.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static void validateKey(String key) {
        if (key == null || key.startsWith("/") || !ReportStorage.KEY_PATTERN.matcher(key).matches()) {
            throw new SecurityException("Invalid storage key: " + key);
        }
    }

    private static @Nullable String normalizeSse(@Nullable String sse) {
        if (sse == null || sse.isBlank() || "none".equalsIgnoreCase(sse)) {
            return null;
        }
        if ("AES256".equalsIgnoreCase(sse)) {
            return ServerSideEncryption.AES256.toString();
        }
        throw new IllegalArgumentException("Unsupported nabeh.report.s3.sse value: " + sse);
    }

    /**
     * Sink for S3. Buffers up to one 5 MiB part in memory; initiates multipart only when the stream exceeds 5 MiB.
     * {@code commit()} completes the multipart upload; {@code close()} without commit aborts it.
     */
    private class S3ReportSink implements ReportSink {
        private final String key;
        private final String contentType;
        private final long maxBytes;
        private final byte[] buffer = new byte[(int) MIN_PART_SIZE];
        private int bufferPos;
        private long bytesWritten;
        private String uploadId;
        private int partNumber;
        private boolean multipartStarted;
        private boolean putCompleted;
        private boolean committed;
        private final List<CompletedPart> completedParts = new ArrayList<>();

        S3ReportSink(String key, String contentType, long maxBytes) {
            this.key = key;
            this.contentType = contentType;
            this.maxBytes = maxBytes;
        }

        @Override
        public OutputStream out() {
            return new CountingOutputStream();
        }

        @Override
        public long bytesWritten() {
            return bytesWritten;
        }

        @Override
        public void commit() throws IOException {
            try {
                flushRemaining();
                if (multipartStarted) {
                    s3.completeMultipartUpload(CompleteMultipartUploadRequest.builder().bucket(bucket).key(key)
                            .uploadId(uploadId)
                            .multipartUpload(CompletedMultipartUpload.builder().parts(completedParts).build()).build());
                } else if (!putCompleted) {
                    putObject(ByteBuffer.allocate(0));
                }
                committed = true;
            } catch (SdkException e) {
                abortQuietly();
                throw new IOException("Failed to commit S3 upload: " + key, e);
            }
        }

        @Override
        public void close() throws IOException {
            if (committed) {
                return;
            }
            abortQuietly();
        }

        private void flushRemaining() throws IOException {
            if (bufferPos > 0) {
                uploadPart(ByteBuffer.wrap(buffer, 0, bufferPos), bufferPos, true);
                bufferPos = 0;
            }
        }

        private void checkCap(int len) throws IOException {
            if (maxBytes > 0 && bytesWritten + len > maxBytes) {
                abortQuietly();
                throw new ReportByteLimitExceededException(maxBytes, bytesWritten + len);
            }
        }

        private class CountingOutputStream extends OutputStream {
            @Override
            public void write(int b) throws IOException {
                checkCap(1);
                if (bufferPos == buffer.length) {
                    flushFullBuffer();
                }
                buffer[bufferPos++] = (byte) b;
                bytesWritten++;
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                checkCap(len);
                while (len > 0) {
                    if (bufferPos == buffer.length) {
                        flushFullBuffer();
                    }
                    int space = buffer.length - bufferPos;
                    int chunk = Math.min(len, space);
                    System.arraycopy(b, off, buffer, bufferPos, chunk);
                    bufferPos += chunk;
                    off += chunk;
                    len -= chunk;
                    bytesWritten += chunk;
                }
            }
        }

        private void flushFullBuffer() throws IOException {
            uploadPart(ByteBuffer.wrap(buffer), buffer.length, false);
            bufferPos = 0;
        }

        private void uploadPart(ByteBuffer data, int len, boolean last) throws IOException {
            try {
                if (!multipartStarted) {
                    if (last) {
                        putObject(data);
                        return;
                    }
                    CreateMultipartUploadResponse create = s3.createMultipartUpload(createMultipartRequest());
                    uploadId = create.uploadId();
                    partNumber = 0;
                    multipartStarted = true;
                }
                partNumber++;
                UploadPartResponse part = s3
                        .uploadPart(
                                UploadPartRequest.builder().bucket(bucket).key(key).uploadId(uploadId)
                                        .partNumber(partNumber).contentLength((long) len).build(),
                                RequestBody.fromByteBuffer(data));
                completedParts.add(CompletedPart.builder().partNumber(partNumber).eTag(part.eTag()).build());
            } catch (SdkException e) {
                abortQuietly();
                throw new IOException("Failed to upload S3 part: " + key, e);
            }
        }

        private CreateMultipartUploadRequest createMultipartRequest() {
            CreateMultipartUploadRequest.Builder builder = CreateMultipartUploadRequest.builder().bucket(bucket)
                    .key(key).contentType(contentType);
            if (serverSideEncryption != null) {
                builder.serverSideEncryption(serverSideEncryption);
            }
            return builder.build();
        }

        private void putObject(ByteBuffer data) {
            PutObjectRequest.Builder builder = PutObjectRequest.builder().bucket(bucket).key(key)
                    .contentType(contentType);
            if (serverSideEncryption != null) {
                builder.serverSideEncryption(serverSideEncryption);
            }
            s3.putObject(builder.build(), RequestBody.fromByteBuffer(data));
            putCompleted = true;
        }

        private void abortQuietly() {
            if (uploadId != null) {
                try {
                    s3.abortMultipartUpload(
                            AbortMultipartUploadRequest.builder().bucket(bucket).key(key).uploadId(uploadId).build());
                } catch (Exception ignored) {
                    // best effort
                }
            }
        }
    }
}
