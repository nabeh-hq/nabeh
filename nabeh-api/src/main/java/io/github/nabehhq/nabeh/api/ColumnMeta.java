package io.github.nabehhq.nabeh.api;

/**
 * Metadata for a single column returned in the query result set.
 *
 * @param name
 *            label or column name as returned by JDBC
 * @param typeName
 *            SQL type name (e.g. VARCHAR, INTEGER, TIMESTAMP)
 * @param displaySize
 *            column character display width
 * @param nullable
 *            true if the column allows NULL values
 */
public record ColumnMeta(String name, String typeName, int displaySize, boolean nullable) {
}
