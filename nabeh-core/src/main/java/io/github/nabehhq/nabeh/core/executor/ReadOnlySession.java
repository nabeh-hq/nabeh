package io.github.nabehhq.nabeh.core.executor;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * Session-level read-only enforcement shared by the interactive and streaming executors. Issues one
 * {@code SET SESSION ... READ ONLY} statement chosen for the connected database product, and is the single
 * defense-in-depth point alongside the pool-level {@code readOnly=true}. Products without a known statement fall back
 * to the portable JDBC {@link Connection#setReadOnly(boolean)} flag.
 */
public final class ReadOnlySession {

    private static final String POSTGRES_STATEMENT = "SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY";
    private static final String MYSQL_STATEMENT = "SET SESSION TRANSACTION READ ONLY";

    private ReadOnlySession() {
    }

    /**
     * Enforce read-only semantics on the given connection.
     *
     * @param connection
     *            the open JDBC connection
     *
     * @throws SQLException
     *             if the read-only session statement or flag cannot be applied
     */
    public static void enforce(Connection connection) throws SQLException {
        Objects.requireNonNull(connection, "connection must not be null");
        String statement = statementFor(connection);
        if (statement == null) {
            connection.setReadOnly(true);
            return;
        }
        try (Statement sessionStmt = connection.createStatement()) {
            sessionStmt.execute(statement);
        }
    }

    private static @Nullable String statementFor(Connection connection) {
        String product = null;
        String url = null;
        try {
            DatabaseMetaData metaData = connection.getMetaData();
            if (metaData != null) {
                product = metaData.getDatabaseProductName();
                url = metaData.getURL();
            }
        } catch (SQLException ignored) {
            // Metadata is best effort; an unknown product uses the portable flag
        }
        String combined = ((product == null ? "" : product) + " " + (url == null ? "" : url)).toLowerCase(Locale.ROOT);
        if (combined.contains("postgre")) {
            return POSTGRES_STATEMENT;
        }
        if (combined.contains("mysql") || combined.contains("mariadb")) {
            return MYSQL_STATEMENT;
        }
        return null;
    }
}
