package io.github.nabehhq.nabeh.core.semantic.linking;

/**
 * Port for selecting schema fragments relevant to a user question.
 */
public interface SchemaLinker {

    /**
     * Resolves relevant schema entities, producing a {@link SchemaLinkResult}.
     *
     * @param request
     *            linking parameters
     *
     * @return link result containing selection and plan hints
     */
    SchemaLinkResult link(SchemaLinkRequest request);
}
