package io.github.nabehhq.nabeh.properties.storage;

/**
 * JDBC configuration specific for cache storage. pgvector SQL cache. {@code table} is the vector index.
 * {@code entryTable} is the exact-key table. Both are created on the writable datasource, never on
 * {@code nabehDataSource}.
 */
public class CacheJdbcConfig {
    private String table = "nabeh_sql_cache";
    private String entryTable = "nabeh_sql_cache_entry";
    private boolean initializeSchema = true;

    public String getTable() {
        return table;
    }

    public void setTable(String table) {
        this.table = table;
    }

    public String getEntryTable() {
        return entryTable;
    }

    public void setEntryTable(String entryTable) {
        this.entryTable = entryTable;
    }

    public boolean isInitializeSchema() {
        return initializeSchema;
    }

    public void setInitializeSchema(boolean initializeSchema) {
        this.initializeSchema = initializeSchema;
    }
}
