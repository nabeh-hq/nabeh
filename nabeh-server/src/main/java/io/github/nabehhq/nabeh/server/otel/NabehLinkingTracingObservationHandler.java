package io.github.nabehhq.nabeh.server.otel;

import io.github.nabehhq.nabeh.observe.NabehSpanLink;
import io.micrometer.observation.Observation;
import io.micrometer.tracing.Link;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;

/**
 * Keeps Boot's tracing handler and, when an observation carries a {@link NabehSpanLink}, starts a root span that links
 * the captured admission context instead of parenting to it.
 */
public class NabehLinkingTracingObservationHandler extends DefaultTracingObservationHandler {

    public NabehLinkingTracingObservationHandler(Tracer tracer) {
        super(tracer);
    }

    @Override
    public void onStart(Observation.Context context) {
        NabehSpanLink link = context.get(NabehSpanLink.class);
        if (link == null || !NabehSpanLink.valid(link.traceId(), link.spanId())) {
            super.onStart(context);
            return;
        }
        Tracer tracer = getTracer();
        Span span = tracer.spanBuilder().setNoParent().addLink(new Link(
                tracer.traceContextBuilder().traceId(link.traceId()).spanId(link.spanId()).sampled(true).build()))
                .start();
        getTracingContext(context).setSpan(span);
    }
}
