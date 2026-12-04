package io.github.nabehhq.nabeh.report.storage;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;

/**
 * A sink that distinguishes "commit" (success) from "close" (abort). A plain {@link OutputStream} cannot express this,
 * and {@code delete(key)} cannot abort an in-flight multipart upload.
 * <p>
 * The service uses try-with-resources and calls {@link #commit()} only after the renderer returns. Any exception closes
 * the sink without a commit, which aborts the upload and leaves no object behind.
 */
public interface ReportSink extends Closeable {

    /**
     * Returns the stream to write report bytes to.
     */
    OutputStream out();

    /**
     * Bytes written so far (for byte-cap accounting).
     */
    long bytesWritten();

    /**
     * Success path only: finalize and make the object durable.
     */
    void commit() throws IOException;

    /**
     * Abort unless {@link #commit()} succeeded. Implementations must be idempotent.
     */
    @Override
    void close() throws IOException;
}
