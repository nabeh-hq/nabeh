package io.github.nabehhq.nabeh.observe;

import org.jspecify.annotations.Nullable;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * W3C trace and span ids copied onto a later root span as a link. Captured at admission; the worker does not keep the
 * admitting observation open. When the current observation has no trace context, there is no link.
 */
public record NabehSpanLink(String traceId, String spanId) {

    /**
     * A W3C trace id is 32 hex characters and a span id is 16, and neither is all zeros. Anything else cannot be placed
     * on an OpenTelemetry link.
     */
    public static boolean valid(String traceId, String spanId) {
        return hex(traceId, 32) && hex(spanId, 16);
    }

    public static @Nullable NabehSpanLink capture(ObservationRegistry registry) {
        Observation current = registry.getCurrentObservation();
        if (current == null) {
            return null;
        }
        Object traceContext = traceContext(current.getContext());
        if (traceContext == null) {
            return null;
        }
        String traceId = invoke(traceContext, "traceId");
        String spanId = invoke(traceContext, "spanId");
        if (!valid(traceId, spanId)) {
            return null;
        }
        return new NabehSpanLink(traceId, spanId);
    }

    private static boolean hex(String value, int length) {
        if (value == null || value.length() != length) {
            return false;
        }
        boolean zero = true;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean digit = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!digit) {
                return false;
            }
            if (c != '0') {
                zero = false;
            }
        }
        return !zero;
    }

    private static @Nullable Object traceContext(Observation.ContextView context) {
        try {
            Class<?> type = Class.forName("io.micrometer.tracing.TraceContext");
            Object direct = context.get(type);
            if (direct != null) {
                return direct;
            }
            Class<?> tracingContext = Class
                    .forName("io.micrometer.tracing.handler.TracingObservationHandler$TracingContext");
            Object holder = context.get(tracingContext);
            if (holder == null) {
                return null;
            }
            Object span = holder.getClass().getMethod("getSpan").invoke(holder);
            if (span == null) {
                return null;
            }
            return span.getClass().getMethod("context").invoke(span);
        } catch (ReflectiveOperationException | LinkageError ex) {
            return null;
        }
    }

    private static @Nullable String invoke(Object target, String method) {
        try {
            Object value = target.getClass().getMethod(method).invoke(target);
            return value == null ? null : value.toString();
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }
}
