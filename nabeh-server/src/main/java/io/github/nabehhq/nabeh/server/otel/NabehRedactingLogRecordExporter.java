package io.github.nabehhq.nabeh.server.otel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import io.github.nabehhq.nabeh.observe.NabehTextRedaction;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.logs.data.Body;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.resources.Resource;

/**
 * Keeps only code, thread, exception, and trace identifiers on a log record, and rewrites the body. A failure while
 * rewriting drops that record.
 */
public final class NabehRedactingLogRecordExporter implements LogRecordExporter {

    private final LogRecordExporter delegate;
    private final boolean includeStatement;

    public NabehRedactingLogRecordExporter(LogRecordExporter delegate, boolean includeStatement) {
        this.delegate = delegate;
        this.includeStatement = includeStatement;
    }

    @Override
    public CompletableResultCode export(Collection<LogRecordData> logs) {
        List<LogRecordData> redacted = new ArrayList<>(logs.size());
        for (LogRecordData record : logs) {
            try {
                redacted.add(redact(record));
            } catch (RuntimeException ex) {
                // Drop the record. Never export it unredacted and never fail the caller.
            }
        }
        return delegate.export(redacted);
    }

    private LogRecordData redact(LogRecordData record) {
        String body = record.getBody() == null ? "" : record.getBody().asString();
        Body rewritten = Body.string(NabehTextRedaction.redactLogText(body, includeStatement));
        Attributes attributes = NabehExportAttributes.logAttributes(record.getAttributes(), includeStatement);
        return new RedactedLog(record, rewritten, attributes);
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    private static final class RedactedLog implements LogRecordData {
        private final LogRecordData delegate;
        private final Body body;
        private final Attributes attributes;

        RedactedLog(LogRecordData delegate, Body body, Attributes attributes) {
            this.delegate = delegate;
            this.body = body;
            this.attributes = attributes;
        }

        @Override
        public Resource getResource() {
            return delegate.getResource();
        }

        @Override
        public InstrumentationScopeInfo getInstrumentationScopeInfo() {
            return delegate.getInstrumentationScopeInfo();
        }

        @Override
        public long getTimestampEpochNanos() {
            return delegate.getTimestampEpochNanos();
        }

        @Override
        public long getObservedTimestampEpochNanos() {
            return delegate.getObservedTimestampEpochNanos();
        }

        @Override
        public SpanContext getSpanContext() {
            return delegate.getSpanContext();
        }

        @Override
        public Severity getSeverity() {
            return delegate.getSeverity();
        }

        @Override
        public String getSeverityText() {
            return delegate.getSeverityText();
        }

        @Override
        public Body getBody() {
            return body;
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        @Override
        public int getTotalAttributeCount() {
            return attributes.size();
        }
    }
}
