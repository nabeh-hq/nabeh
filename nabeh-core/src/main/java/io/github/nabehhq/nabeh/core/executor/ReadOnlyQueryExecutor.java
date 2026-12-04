package io.github.nabehhq.nabeh.core.executor;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.api.ColumnMeta;
import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ResultTooLargeException;
import io.github.nabehhq.nabeh.core.guard.SqlLiteralMasker;

/**
 * Executes SQL statements over a dedicated read-only DataSource with strict timeouts, caps, cooperative cancellation,
 * and non-DDL health probes.
 */
public class ReadOnlyQueryExecutor {

    private static final Logger log = LoggerFactory.getLogger(ReadOnlyQueryExecutor.class);

    private final DataSource dataSource;
    private final int defaultTimeoutSeconds;
    private final int defaultMaxRows;
    private final long defaultMaxBytes;

    public ReadOnlyQueryExecutor(DataSource dataSource) {
        this(dataSource, 5, 1000, 2 * 1024 * 1024L);
    }

    public ReadOnlyQueryExecutor(DataSource dataSource, int defaultTimeoutSeconds, int defaultMaxRows,
            long defaultMaxBytes) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.defaultTimeoutSeconds = defaultTimeoutSeconds > 0 ? defaultTimeoutSeconds : 5;
        this.defaultMaxRows = defaultMaxRows > 0 ? defaultMaxRows : 1000;
        this.defaultMaxBytes = defaultMaxBytes > 0 ? defaultMaxBytes : 2 * 1024 * 1024L;
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    public int getDefaultMaxRows() {
        return defaultMaxRows;
    }

    public ExecutionResult execute(String sql) throws SQLException {
        return execute(sql, defaultTimeoutSeconds, defaultMaxRows, defaultMaxBytes, null);
    }

    public ExecutionResult execute(String sql, int timeoutSeconds, int maxRows, long maxBytes) throws SQLException {
        return execute(sql, timeoutSeconds, maxRows, maxBytes, null);
    }

    public ExecutionResult execute(String sql, int timeoutSeconds, int maxRows, long maxBytes,
            @Nullable QueryCancellation cancellation) throws SQLException {
        return execute(sql, timeoutSeconds, maxRows, maxBytes, false, cancellation);
    }

    /**
     * Executes a read-only SQL statement with optional non-materialized {@code probeHasMore} sentinel check. When
     * {@code probeHasMore} is {@code true}, {@code stmt.setMaxRows} allows {@code maxRows + 1} rows and one single
     * {@code rs.next()} check determines whether an extra row exists without materializing its columns or counting it
     * toward {@code maxBytes}.
     */
    public ExecutionResult execute(String sql, int timeoutSeconds, int maxRows, long maxBytes, boolean probeHasMore,
            @Nullable QueryCancellation cancellation) throws SQLException {
        Objects.requireNonNull(sql, "sql must not be null");

        if (cancellation != null && cancellation.isCancelled()) {
            throw new ExecutionTimeoutException("Database query was cancelled before execution started");
        }

        int effectiveTimeout = timeoutSeconds > 0 ? timeoutSeconds : defaultTimeoutSeconds;
        int effectiveMaxRows = maxRows > 0 ? maxRows : defaultMaxRows;
        long effectiveMaxBytes = maxBytes > 0 ? maxBytes : defaultMaxBytes;
        int statementMaxRows = probeHasMore ? (int) Math.min((long) effectiveMaxRows + 1L, Integer.MAX_VALUE)
                : effectiveMaxRows;

        try (Connection conn = dataSource.getConnection()) {
            try {
                conn.setReadOnly(true);
            } catch (SQLException e) {
                log.debug("DataSource connection does not support setReadOnly: {}", e.getMessage());
            }

            ReadOnlySession.enforce(conn);

            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                if (cancellation instanceof JdbcQueryCancellation jqc) {
                    jqc.bind(stmt);
                }
                try {
                    stmt.setQueryTimeout(effectiveTimeout);
                    stmt.setMaxRows(statementMaxRows);

                    try (ResultSet rs = stmt.executeQuery()) {
                        ResultSetMetaData meta = rs.getMetaData();
                        int colCount = meta.getColumnCount();
                        List<ColumnMeta> columns = new ArrayList<>(colCount);

                        for (int i = 1; i <= colCount; i++) {
                            columns.add(new ColumnMeta(meta.getColumnLabel(i), meta.getColumnTypeName(i),
                                    meta.getColumnDisplaySize(i),
                                    meta.isNullable(i) != ResultSetMetaData.columnNoNulls));
                        }

                        List<Map<String, Object>> rows = new ArrayList<>();
                        long totalBytes = 0;
                        int rowCount = 0;
                        boolean hasMore = false;

                        while (rs.next()) {
                            if (effectiveMaxRows > 0 && rowCount >= effectiveMaxRows) {
                                hasMore = probeHasMore;
                                break;
                            }

                            Map<String, Object> row = new LinkedHashMap<>(colCount);
                            for (int i = 1; i <= colCount; i++) {
                                String colLabel = meta.getColumnLabel(i);
                                Object val = toJsonSafeValue(rs.getObject(i));
                                row.put(colLabel, val);

                                if (val instanceof String s) {
                                    totalBytes += s.length() * 2L;
                                } else if (val instanceof byte[] b) {
                                    totalBytes += b.length;
                                } else {
                                    totalBytes += 8;
                                }
                            }

                            if (effectiveMaxBytes > 0 && totalBytes > effectiveMaxBytes) {
                                throw new ResultTooLargeException(
                                        "Result set exceeded byte limit of " + effectiveMaxBytes + " bytes", totalBytes,
                                        effectiveMaxBytes);
                            }

                            rows.add(row);
                            rowCount++;
                        }

                        return new ExecutionResult(columns, rows, rowCount, totalBytes, hasMore);
                    } catch (SQLTimeoutException e) {
                        throw new ExecutionTimeoutException(
                                "Database query timed out after " + effectiveTimeout + " seconds: " + e.getMessage(),
                                e);
                    }
                } finally {
                    if (cancellation instanceof JdbcQueryCancellation jqc) {
                        jqc.unbind();
                    }
                }
            }
        } catch (SQLException e) {
            String sqlState = e.getSQLState();
            if (sqlState == null || sqlState.startsWith("08")) {
                log.warn("SQL execution failed on connection (SQLState={})", sqlState);
            } else {
                log.info("SQL execution rejected by database (SQLState={}): {}", sqlState, SqlLiteralMasker.mask(sql));
            }
            log.debug("SQL execution failure detail: {}", e.getMessage());
            throw e;
        }
    }

    /**
     * Probes connectivity and read-only enforcement without executing DDL. Safe to invoke repeatedly on Actuator health
     * scrapes.
     */
    public StartupProbeResult probeConnectivity() {
        try (Connection conn = dataSource.getConnection()) {
            boolean readOnlyConfigured = false;
            try {
                conn.setReadOnly(true);
                readOnlyConfigured = true;
            } catch (SQLException e) {
                log.debug("Unable to set connection read-only: {}", e.getMessage());
            }

            try (Statement stmt = conn.createStatement()) {
                stmt.execute("SELECT 1");
                return new StartupProbeResult(true, readOnlyConfigured, false, null, false);
            }
        } catch (Exception e) {
            return new StartupProbeResult(false, false, false, "Connection probe failed: " + e.getMessage(), false);
        }
    }

    /**
     * Probes user privileges once at startup to detect write or DDL privileges.
     */
    public StartupProbeResult probePrivileges(@Nullable String dialect) {
        try (Connection conn = dataSource.getConnection()) {
            boolean readOnlyConfigured = false;
            try {
                conn.setReadOnly(true);
                readOnlyConfigured = true;
            } catch (SQLException e) {
                log.debug("Unable to set connection read-only: {}", e.getMessage());
            }

            String d = dialect != null ? dialect.trim().toLowerCase(Locale.ROOT) : "";
            boolean writable = false;
            boolean unknown = false;
            String warning = null;

            if (d.contains("postgres")) {
                try (Statement stmt = conn.createStatement();
                        ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM information_schema.table_privileges "
                                + "WHERE grantee IN (current_user, 'PUBLIC') "
                                + "AND privilege_type IN ('INSERT', 'UPDATE', 'DELETE', 'TRUNCATE')")) {
                    if (rs.next() && rs.getInt(1) > 0) {
                        writable = true;
                        warning = "PostgreSQL user has write privileges (" + rs.getInt(1)
                                + " write table grants detected).";
                    }
                } catch (SQLException e) {
                    try (Statement stmt = conn.createStatement()) {
                        conn.setAutoCommit(false);
                        try {
                            stmt.execute("CREATE TABLE __nabeh_priv_probe (id INT)");
                            writable = true;
                            warning = "PostgreSQL user has DDL CREATE privileges.";
                        } finally {
                            conn.rollback();
                            conn.setAutoCommit(true);
                        }
                    } catch (SQLException ignored) {
                        // Table creation denied -> read-only
                    }
                }
            } else if (d.contains("mysql") || d.contains("mariadb")) {
                try (Statement stmt = conn.createStatement();
                        ResultSet rs = stmt.executeQuery("SHOW GRANTS")) {
                    while (rs.next()) {
                        String grant = rs.getString(1).toUpperCase(Locale.ROOT);
                        if (grant.contains("ALL PRIVILEGES") || grant.contains("INSERT") || grant.contains("UPDATE")
                                || grant.contains("DELETE") || grant.contains("CREATE") || grant.contains("DROP")
                                || grant.contains("ALTER")) {
                            writable = true;
                            warning = "MySQL user has write/DDL privileges detected in SHOW GRANTS.";
                            break;
                        }
                    }
                } catch (SQLException e) {
                    unknown = true;
                    warning = "Unable to inspect MySQL grants: " + e.getMessage();
                }
            } else if (d.contains("h2")) {
                String configuredUrl = extractJdbcUrl();
                if (configuredUrl != null && configuredUrl.toUpperCase(Locale.ROOT).contains("ACCESS_MODE_DATA=R")) {
                    writable = false;
                } else {
                    try (Statement stmt = conn.createStatement();
                            ResultSet rs = stmt.executeQuery(
                                    "SELECT IS_ADMIN FROM INFORMATION_SCHEMA.USERS WHERE USER_NAME = CURRENT_USER")) {
                        if (rs.next() && !rs.getBoolean(1)) {
                            try {
                                stmt.execute("CREATE TABLE __nabeh_priv_probe (id INT)");
                                writable = true;
                                warning = "H2 user has DDL/write privileges.";
                                try {
                                    stmt.execute("DROP TABLE __nabeh_priv_probe");
                                } catch (Exception ignored) {
                                }
                            } catch (SQLException ignored) {
                                writable = false;
                            }
                        } else {
                            writable = true;
                            warning = "H2 database user has ADMIN privileges and ACCESS_MODE_DATA=r is not configured.";
                        }
                    } catch (Exception e) {
                        try (Statement stmt = conn.createStatement()) {
                            stmt.execute("CREATE TABLE __nabeh_priv_probe (id INT)");
                            writable = true;
                            warning = "H2 database connection is writable (ACCESS_MODE_DATA=r not configured).";
                            try {
                                stmt.execute("DROP TABLE __nabeh_priv_probe");
                            } catch (Exception ignored) {
                            }
                        } catch (SQLException ignored) {
                            writable = false;
                        }
                    }
                }
            } else {
                unknown = true;
                warning = "Privilege check inconclusive for unsupported dialect '" + dialect + "'.";
            }

            return new StartupProbeResult(true, readOnlyConfigured, writable, warning, unknown);
        } catch (Exception e) {
            return new StartupProbeResult(false, false, false, "Privilege probe connection failed: " + e.getMessage(),
                    false);
        }
    }

    /**
     * Convert JDBC driver-specific values (MySQL DATETIME/DATE especially) into types Jackson can serialize for the
     * chat UI SSE payload.
     */
    static @Nullable Object toJsonSafeValue(@Nullable Object val) {
        if (val == null) {
            return null;
        }
        if (val instanceof LocalDateTime ldt) {
            return ldt.toString();
        }
        if (val instanceof LocalDate ld) {
            return ld.toString();
        }
        if (val instanceof LocalTime lt) {
            return lt.toString();
        }
        if (val instanceof OffsetDateTime odt) {
            return odt.toString();
        }
        if (val instanceof Timestamp ts) {
            return ts.toInstant().toString();
        }
        if (val instanceof Date d) {
            return d.toLocalDate().toString();
        }
        if (val instanceof Time t) {
            return t.toLocalTime().toString();
        }
        return val;
    }

    private @Nullable String extractJdbcUrl() {
        try {
            var method = dataSource.getClass().getMethod("getJdbcUrl");
            Object val = method.invoke(dataSource);
            if (val instanceof String s)
                return s;
        } catch (Exception ignored) {
        }

        try {
            var method = dataSource.getClass().getMethod("getUrl");
            Object val = method.invoke(dataSource);
            if (val instanceof String s)
                return s;
        } catch (Exception ignored) {
        }

        try {
            var method = dataSource.getClass().getMethod("getURL");
            Object val = method.invoke(dataSource);
            if (val instanceof String s)
                return s;
        } catch (Exception ignored) {
        }

        return null;
    }

    /**
     * Legacy probe method delegating to probeConnectivity without running DDL.
     */
    public StartupProbeResult probe() {
        return probeConnectivity();
    }
}
