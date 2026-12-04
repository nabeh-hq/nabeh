package io.github.nabehhq.nabeh.server.otel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import io.github.nabehhq.nabeh.observe.NabehTextRedaction;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;

/**
 * Drops span attributes that are not on the allowlist, drops baggage, and caps exception events. Span links are kept so
 * a report span still points at the admission trace; link attributes go through the same allowlist. A failure while
 * rewriting a span drops that span. The delegate never sees the original record.
 */
public final class NabehRedactingSpanExporter implements SpanExporter {

    private final SpanExporter delegate;
    private final boolean includeStatement;

    public NabehRedactingSpanExporter(SpanExporter delegate, boolean includeStatement) {
        this.delegate = delegate;
        this.includeStatement = includeStatement;
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        List<SpanData> redacted = new ArrayList<>(spans.size());
        for (SpanData span : spans) {
            try {
                redacted.add(redact(span));
            } catch (RuntimeException ex) {
                // Drop the record. Never export it unredacted and never fail the caller.
            }
        }
        return delegate.export(redacted);
    }

    private SpanData redact(SpanData span) {
        Attributes attributes = NabehExportAttributes.allowlist(span.getAttributes(), includeStatement);
        List<EventData> events = new ArrayList<>(span.getEvents().size());
        for (EventData event : span.getEvents()) {
            events.add(redactEvent(event));
        }
        return new RedactedSpan(span, attributes, List.copyOf(events), redactLinks(span.getLinks()));
    }

    private List<LinkData> redactLinks(List<LinkData> links) {
        if (links == null || links.isEmpty()) {
            return List.of();
        }
        List<LinkData> redacted = new ArrayList<>(links.size());
        for (LinkData link : links) {
            Attributes source = link.getAttributes() == null ? Attributes.empty() : link.getAttributes();
            redacted.add(
                    LinkData.create(link.getSpanContext(), NabehExportAttributes.allowlist(source, includeStatement)));
        }
        return List.copyOf(redacted);
    }

    private EventData redactEvent(EventData event) {
        if (!"exception".equals(event.getName())) {
            return event;
        }
        Attributes source = event.getAttributes();
        String type = source.get(AttributeKey.stringKey("exception.type"));
        String message = source.get(AttributeKey.stringKey("exception.message"));
        String stack = source.get(AttributeKey.stringKey("exception.stacktrace"));
        boolean mask = !includeStatement && NabehTextRedaction.dataBearingTypeName(type);
        if (mask && message != null) {
            message = NabehTextRedaction.maskQuotedLiterals(message);
        }
        if (message != null) {
            message = NabehTextRedaction.truncate(message, NabehTextRedaction.MESSAGE_MAX);
        }
        if (stack != null) {
            stack = NabehTextRedaction.truncate(stack, NabehTextRedaction.STACK_MAX);
        }
        final String finalMessage = message;
        final String finalStack = stack;
        AttributesBuilder builder = Attributes.builder();
        source.forEach((key, value) -> {
            if ("exception.message".equals(key.getKey()) && finalMessage != null) {
                builder.put(AttributeKey.stringKey("exception.message"), finalMessage);
            } else if ("exception.stacktrace".equals(key.getKey()) && finalStack != null) {
                builder.put(AttributeKey.stringKey("exception.stacktrace"), finalStack);
            } else if (value instanceof String text) {
                builder.put(AttributeKey.stringKey(key.getKey()), text);
            } else if (value instanceof Long number) {
                builder.put(AttributeKey.longKey(key.getKey()), number);
            } else if (value instanceof Boolean flag) {
                builder.put(AttributeKey.booleanKey(key.getKey()), flag);
            } else if (value instanceof Double number) {
                builder.put(AttributeKey.doubleKey(key.getKey()), number);
            }
        });
        return EventData.create(event.getEpochNanos(), event.getName(), builder.build(),
                event.getTotalAttributeCount());
    }

    @Override
    public CompletableResultCode flush() {
        return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
        return delegate.shutdown();
    }

    private static final class RedactedSpan extends DelegatingSpanData {
        private final Attributes attributes;
        private final List<EventData> events;
        private final List<LinkData> links;

        RedactedSpan(SpanData delegate, Attributes attributes, List<EventData> events, List<LinkData> links) {
            super(delegate);
            this.attributes = attributes;
            this.events = events;
            this.links = links;
        }

        @Override
        public Attributes getAttributes() {
            return attributes;
        }

        @Override
        public List<EventData> getEvents() {
            return events;
        }

        @Override
        public int getTotalAttributeCount() {
            return attributes.size();
        }

        @Override
        public List<LinkData> getLinks() {
            return links;
        }

        @Override
        public int getTotalRecordedLinks() {
            return links.size();
        }
    }
}
