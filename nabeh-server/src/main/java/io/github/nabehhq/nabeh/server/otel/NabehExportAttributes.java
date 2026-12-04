package io.github.nabehhq.nabeh.server.otel;

import io.github.nabehhq.nabeh.observe.NabehObservationKeys;
import io.github.nabehhq.nabeh.observe.NabehTextRedaction;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;

/**
 * Shared attribute rewriting for the span and log exporters.
 */
final class NabehExportAttributes {

    private NabehExportAttributes() {
    }

    static Attributes allowlist(Attributes source, boolean includeStatement) {
        AttributesBuilder builder = Attributes.builder();
        source.forEach((key, value) -> copyAllowed(builder, key.getKey(), value, includeStatement));
        return builder.build();
    }

    static Attributes logAttributes(Attributes source, boolean includeStatement) {
        AttributesBuilder builder = Attributes.builder();
        source.forEach((key, value) -> {
            String name = key.getKey();
            if (!keepLogKey(name)) {
                return;
            }
            if ("exception.message".equals(name) && value instanceof String text) {
                builder.put(AttributeKey.stringKey(name), NabehTextRedaction.redactLogText(text, includeStatement));
                return;
            }
            if ("exception.stacktrace".equals(name) && value instanceof String text) {
                builder.put(AttributeKey.stringKey(name),
                        NabehTextRedaction.truncate(text, NabehTextRedaction.STACK_MAX));
                return;
            }
            copyValue(builder, name, value);
        });
        return builder.build();
    }

    private static void copyAllowed(AttributesBuilder builder, String name, Object value, boolean includeStatement) {
        if (name.startsWith("baggage")) {
            return;
        }
        if (!NabehObservationKeys.allowed(name, includeStatement)) {
            return;
        }
        if (value instanceof String text) {
            builder.put(AttributeKey.stringKey(name), NabehObservationKeys.stripQuery(name, text));
            return;
        }
        copyValue(builder, name, value);
    }

    private static boolean keepLogKey(String name) {
        return "trace_id".equals(name) || "span_id".equals(name) || name.startsWith("code.")
                || name.startsWith("thread.") || name.startsWith("exception.");
    }

    private static void copyValue(AttributesBuilder builder, String name, Object value) {
        if (value instanceof String text) {
            builder.put(AttributeKey.stringKey(name), text);
        } else if (value instanceof Long number) {
            builder.put(AttributeKey.longKey(name), number);
        } else if (value instanceof Boolean flag) {
            builder.put(AttributeKey.booleanKey(name), flag);
        } else if (value instanceof Double number) {
            builder.put(AttributeKey.doubleKey(name), number);
        }
    }
}
