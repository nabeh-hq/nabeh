package io.github.nabehhq.nabeh.core.executor;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * Supported streaming dialects and their cursor strategy.
 */
public enum Dialect {
    POSTGRESQL("postgres", "postgresql"), MYSQL("mysql"), MARIADB("mariadb"), H2("h2");

    private final String primary;
    private final @Nullable String alias;

    Dialect(String primary, @Nullable String alias) {
        this.primary = primary;
        this.alias = alias;
    }

    Dialect(String primary) {
        this(primary, null);
    }

    public String primary() {
        return primary;
    }

    /**
     * Detect the dialect from a JDBC connection's metadata or URL.
     *
     * @param connection
     *            an open connection
     *
     * @return the matching dialect
     *
     * @throws DialectNotSupportedException
     *             if the dialect is H2 or otherwise unsupported
     */
    public static Dialect of(Connection connection) {
        Objects.requireNonNull(connection, "connection must not be null");
        String product;
        String url;
        try {
            product = connection.getMetaData().getDatabaseProductName();
        } catch (SQLException e) {
            product = null;
        }
        try {
            url = connection.getMetaData().getURL();
        } catch (SQLException e) {
            url = null;
        }
        return Dialect.of(product, url);
    }

    static Dialect of(@Nullable String product, @Nullable String url) {
        String combined = ((product == null ? "" : product) + " " + (url == null ? "" : url)).toLowerCase(Locale.ROOT);
        if (combined.contains("postgre")) {
            return POSTGRESQL;
        }
        if (combined.contains("mariadb")) {
            return MARIADB;
        }
        if (combined.contains("mysql")) {
            return MYSQL;
        }
        if (combined.contains("h2")) {
            throw new DialectNotSupportedException(
                    "H2 does not support server-side streaming cursors; report execution is not supported on H2");
        }
        throw new DialectNotSupportedException("Unsupported database dialect for report streaming: " + combined.trim());
    }
}
