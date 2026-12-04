package io.github.nabehhq.nabeh.properties.storage;

/**
 * JDBC configuration specific for schema linking. pgvector schema index store options. {@code table} is the vector
 * index table name.
 */
public class SchemaLinkingJdbcConfig {
    private String table = "nabeh_schema_index";

    public String getTable() {
        return table;
    }

    public void setTable(String table) {
        this.table = table;
    }
}
