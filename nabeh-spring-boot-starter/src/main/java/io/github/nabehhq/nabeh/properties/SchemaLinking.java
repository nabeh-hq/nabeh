package io.github.nabehhq.nabeh.properties;

import java.time.Duration;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.semantic.linking.PlannerOptions;
import io.github.nabehhq.nabeh.properties.storage.SchemaLinkingJdbcConfig;
import io.github.nabehhq.nabeh.properties.storage.SchemaLinkingRedisConfig;

/**
 * Configuration for schema linking (vector-based table/column retrieval).
 */
public class SchemaLinking {
    private boolean enabled = true;
    private String mode = "auto";
    private int topK = 24;
    private double similarityThreshold = 0.0;
    private int maxTables = 8;
    private int maxBridgeTables = 4;
    private int maxColumnsPerTable = 20;
    private int maxBusinessTerms = 6;
    private int maxVerifiedQueries = 3;
    private int maxVerifiedQueryPulls = 2;
    private int maxTablesPerVerifiedQuery = 4;
    private int joinHops = 1;
    private int fullRenderMaxTables = 12;
    private int maxPromptChars = 16000;
    private boolean indexSamples = true;
    private boolean includeCatalogIndex = true;
    private int catalogIndexMaxTables = 40;
    private Duration embedTimeout = Duration.ofSeconds(2);
    private int embedBatchSize = 32;
    private boolean indexOnStartup = true;
    private @Nullable String cacheFile;
    private NabehStoreType store = NabehStoreType.MEMORY;
    private boolean initializeSchema = true;
    private final SchemaLinkingJdbcConfig jdbc = new SchemaLinkingJdbcConfig();
    private final SchemaLinkingRedisConfig redis = new SchemaLinkingRedisConfig();

    public NabehStoreType getStore() {
        return store;
    }

    public void setStore(NabehStoreType store) {
        this.store = store != null ? store : NabehStoreType.MEMORY;
    }

    public boolean isInitializeSchema() {
        return initializeSchema;
    }

    public void setInitializeSchema(boolean initializeSchema) {
        this.initializeSchema = initializeSchema;
    }

    public SchemaLinkingJdbcConfig getJdbc() {
        return jdbc;
    }

    public SchemaLinkingRedisConfig getRedis() {
        return redis;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode != null ? mode.trim().toLowerCase() : "auto";
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        if (topK < 1) {
            throw new IllegalArgumentException("top-k must be >= 1");
        }
        this.topK = topK;
    }

    public double getSimilarityThreshold() {
        return similarityThreshold;
    }

    public void setSimilarityThreshold(double similarityThreshold) {
        if (similarityThreshold < 0.0 || similarityThreshold > 1.0) {
            throw new IllegalArgumentException("similarity-threshold must be between 0.0 and 1.0");
        }
        this.similarityThreshold = similarityThreshold;
    }

    public int getMaxTables() {
        return maxTables;
    }

    public void setMaxTables(int maxTables) {
        if (maxTables < 1) {
            throw new IllegalArgumentException("max-tables must be >= 1");
        }
        this.maxTables = maxTables;
    }

    public int getMaxBridgeTables() {
        return maxBridgeTables;
    }

    public void setMaxBridgeTables(int maxBridgeTables) {
        if (maxBridgeTables < 0) {
            throw new IllegalArgumentException("max-bridge-tables must be >= 0");
        }
        this.maxBridgeTables = maxBridgeTables;
    }

    public int getMaxColumnsPerTable() {
        return maxColumnsPerTable;
    }

    public void setMaxColumnsPerTable(int maxColumnsPerTable) {
        if (maxColumnsPerTable < 1) {
            throw new IllegalArgumentException("max-columns-per-table must be >= 1");
        }
        this.maxColumnsPerTable = maxColumnsPerTable;
    }

    public int getMaxBusinessTerms() {
        return maxBusinessTerms;
    }

    public void setMaxBusinessTerms(int maxBusinessTerms) {
        if (maxBusinessTerms < 0) {
            throw new IllegalArgumentException("max-business-terms must be >= 0");
        }
        this.maxBusinessTerms = maxBusinessTerms;
    }

    public int getMaxVerifiedQueries() {
        return maxVerifiedQueries;
    }

    public void setMaxVerifiedQueries(int maxVerifiedQueries) {
        if (maxVerifiedQueries < 0) {
            throw new IllegalArgumentException("max-verified-queries must be >= 0");
        }
        this.maxVerifiedQueries = maxVerifiedQueries;
    }

    public int getMaxVerifiedQueryPulls() {
        return maxVerifiedQueryPulls;
    }

    public void setMaxVerifiedQueryPulls(int maxVerifiedQueryPulls) {
        if (maxVerifiedQueryPulls < 1) {
            throw new IllegalArgumentException("max-verified-query-pulls must be >= 1");
        }
        this.maxVerifiedQueryPulls = maxVerifiedQueryPulls;
    }

    public int getMaxTablesPerVerifiedQuery() {
        return maxTablesPerVerifiedQuery;
    }

    public void setMaxTablesPerVerifiedQuery(int maxTablesPerVerifiedQuery) {
        if (maxTablesPerVerifiedQuery < 1) {
            throw new IllegalArgumentException("max-tables-per-verified-query must be >= 1");
        }
        this.maxTablesPerVerifiedQuery = maxTablesPerVerifiedQuery;
    }

    public int getJoinHops() {
        return joinHops;
    }

    public void setJoinHops(int joinHops) {
        if (joinHops < 0 || joinHops > 2) {
            throw new IllegalArgumentException("join-hops must be between 0 and 2");
        }
        this.joinHops = joinHops;
    }

    public int getFullRenderMaxTables() {
        return fullRenderMaxTables;
    }

    public void setFullRenderMaxTables(int fullRenderMaxTables) {
        if (fullRenderMaxTables < 0) {
            throw new IllegalArgumentException("full-render-max-tables must be >= 0");
        }
        this.fullRenderMaxTables = fullRenderMaxTables;
    }

    public int getMaxPromptChars() {
        return maxPromptChars;
    }

    public void setMaxPromptChars(int maxPromptChars) {
        if (maxPromptChars < 1000) {
            throw new IllegalArgumentException("max-prompt-chars must be >= 1000");
        }
        this.maxPromptChars = maxPromptChars;
    }

    public boolean isIndexSamples() {
        return indexSamples;
    }

    public void setIndexSamples(boolean indexSamples) {
        this.indexSamples = indexSamples;
    }

    public boolean isIncludeCatalogIndex() {
        return includeCatalogIndex;
    }

    public void setIncludeCatalogIndex(boolean includeCatalogIndex) {
        this.includeCatalogIndex = includeCatalogIndex;
    }

    public int getCatalogIndexMaxTables() {
        return catalogIndexMaxTables;
    }

    public void setCatalogIndexMaxTables(int catalogIndexMaxTables) {
        if (catalogIndexMaxTables < 1) {
            throw new IllegalArgumentException("catalog-index-max-tables must be >= 1");
        }
        this.catalogIndexMaxTables = catalogIndexMaxTables;
    }

    public Duration getEmbedTimeout() {
        return embedTimeout;
    }

    public void setEmbedTimeout(Duration embedTimeout) {
        this.embedTimeout = embedTimeout != null ? embedTimeout : Duration.ofSeconds(2);
    }

    public int getEmbedBatchSize() {
        return embedBatchSize;
    }

    public void setEmbedBatchSize(int embedBatchSize) {
        if (embedBatchSize < 1) {
            throw new IllegalArgumentException("embed-batch-size must be >= 1");
        }
        this.embedBatchSize = embedBatchSize;
    }

    public boolean isIndexOnStartup() {
        return indexOnStartup;
    }

    public void setIndexOnStartup(boolean indexOnStartup) {
        this.indexOnStartup = indexOnStartup;
    }

    public @Nullable String getCacheFile() {
        return cacheFile;
    }

    public void setCacheFile(@Nullable String cacheFile) {
        this.cacheFile = cacheFile;
    }

    public PlannerOptions toPlannerOptions() {
        return new PlannerOptions(maxTables, maxBridgeTables, maxColumnsPerTable, maxBusinessTerms, maxVerifiedQueries,
                maxVerifiedQueryPulls, maxTablesPerVerifiedQuery, joinHops, includeCatalogIndex, catalogIndexMaxTables,
                fullRenderMaxTables, maxPromptChars);
    }
}
