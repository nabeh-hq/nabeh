package io.github.nabehhq.nabeh.core.semantic.linking;

/**
 * Options controlling how schema fragments are generated for indexing.
 */
public record SchemaIndexOptions(boolean indexSamples) {
    public static final SchemaIndexOptions DEFAULT = new SchemaIndexOptions(true);
}
