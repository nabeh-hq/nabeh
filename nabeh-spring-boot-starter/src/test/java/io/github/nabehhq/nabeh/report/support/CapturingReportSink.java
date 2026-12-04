package io.github.nabehhq.nabeh.report.support;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;

import io.github.nabehhq.nabeh.report.storage.ReportSink;

/**
 * In-memory {@link ReportSink} that records the bytes, commit/abort state, and whether the sink was closed after a
 * successful commit.
 */
public final class CapturingReportSink implements ReportSink {

    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final OutputStream out = new OutputStream() {
        @Override
        public void write(int b) {
            buffer.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            buffer.write(b, off, len);
        }
    };

    private boolean committed;
    private boolean closed;

    @Override
    public OutputStream out() {
        return out;
    }

    @Override
    public long bytesWritten() {
        return buffer.size();
    }

    @Override
    public void commit() {
        committed = true;
    }

    @Override
    public void close() {
        closed = true;
    }

    public byte[] bytes() {
        return buffer.toByteArray();
    }

    public boolean committed() {
        return committed;
    }

    public boolean closed() {
        return closed;
    }
}
