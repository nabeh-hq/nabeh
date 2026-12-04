package io.github.nabehhq.nabeh.core.semantic.linking;

/**
 * Encapsulates limits and options for schema selection planning.
 */
public record PlannerOptions(int maxTables, int maxBridgeTables, int maxColumnsPerTable, int maxBusinessTerms,
        int maxVerifiedQueries, int maxVerifiedQueryPulls, int maxTablesPerVerifiedQuery, int joinHops,
        boolean includeCatalogIndex, int catalogIndexMaxTables, int fullRenderMaxTables, int maxPromptChars) {
    public PlannerOptions {
        if (maxTables < 1) {
            throw new IllegalArgumentException("maxTables must be >= 1");
        }
        if (maxBridgeTables < 0) {
            throw new IllegalArgumentException("maxBridgeTables must be >= 0");
        }
        if (maxColumnsPerTable < 1) {
            throw new IllegalArgumentException("maxColumnsPerTable must be >= 1");
        }
        if (maxBusinessTerms < 0) {
            throw new IllegalArgumentException("maxBusinessTerms must be >= 0");
        }
        if (maxVerifiedQueries < 0) {
            throw new IllegalArgumentException("maxVerifiedQueries must be >= 0");
        }
        if (maxVerifiedQueryPulls < 1) {
            throw new IllegalArgumentException("maxVerifiedQueryPulls must be >= 1");
        }
        if (maxTablesPerVerifiedQuery < 1) {
            throw new IllegalArgumentException("maxTablesPerVerifiedQuery must be >= 1");
        }
        if (joinHops < 0 || joinHops > 2) {
            throw new IllegalArgumentException("joinHops must be between 0 and 2");
        }
        if (catalogIndexMaxTables < 1) {
            throw new IllegalArgumentException("catalogIndexMaxTables must be >= 1");
        }
        if (fullRenderMaxTables < 0) {
            throw new IllegalArgumentException("fullRenderMaxTables must be >= 0");
        }
        if (maxPromptChars < 1000) {
            throw new IllegalArgumentException("maxPromptChars must be >= 1000");
        }
    }

    public static final PlannerOptions DEFAULT = new PlannerOptions(8, // maxTables
            4, // maxBridgeTables
            20, // maxColumnsPerTable
            6, // maxBusinessTerms
            3, // maxVerifiedQueries
            2, // maxVerifiedQueryPulls
            4, // maxTablesPerVerifiedQuery
            1, // joinHops
            true, // includeCatalogIndex
            40, // catalogIndexMaxTables
            12, // fullRenderMaxTables
            16000 // maxPromptChars
    );
}
