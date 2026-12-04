package io.github.nabehhq.nabeh.core.executor;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.ResultTooLargeException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReadOnlyQueryExecutorTest {

    private JdbcDataSource dataSource;
    private ReadOnlyQueryExecutor executor;

    @BeforeEach
    void setUp() throws SQLException {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:executor_test;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute(
                    "CREATE TABLE items (id INT PRIMARY KEY, name VARCHAR(50), price DECIMAL(10,2), data BINARY(4))");
            stmt.execute("INSERT INTO items VALUES (1, 'Book', 25.50, X'DEADBEEF')");
            stmt.execute("INSERT INTO items VALUES (2, 'Laptop', 1200.00, NULL)");
            stmt.execute("INSERT INTO items VALUES (3, NULL, 2.00, NULL)");
        }

        executor = new ReadOnlyQueryExecutor(dataSource, 5, 100, 1024 * 1024L);
    }

    @Test
    void executesSelectSuccessfully() throws SQLException {
        ExecutionResult result = executor.execute("SELECT id, name, price FROM items ORDER BY id");

        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.columns()).hasSize(3);
        assertThat(result.columns().get(0).name()).isEqualToIgnoringCase("id");
        assertThat(result.columns().get(1).name()).isEqualToIgnoringCase("name");
        assertThat(result.columns().get(2).name()).isEqualToIgnoringCase("price");

        assertThat(result.rows()).hasSize(3);
        assertThat(result.rows().get(0)).containsEntry("NAME", "Book");
        assertThat(result.byteCount()).isPositive();
    }

    @Test
    void handlesNullAndBinaryColumnValues() throws SQLException {
        ExecutionResult result = executor.execute("SELECT id, name, data FROM items ORDER BY id");

        assertThat(result.rowCount()).isEqualTo(3);
        // Row 1 has binary data
        assertThat(result.rows().get(0).get("DATA")).isInstanceOf(byte[].class);
        // Row 3 has null name
        assertThat(result.rows().get(2).get("NAME")).isNull();
        assertThat(result.byteCount()).isPositive();
    }

    @Test
    void enforcesMaxRows() throws SQLException {
        ExecutionResult result = executor.execute("SELECT * FROM items ORDER BY id", 5, 2, 1024 * 1024L);
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.rows()).hasSize(2);
    }

    @Test
    void enforcesMaxBytes() {
        // maxBytes set to a very small budget (e.g. 10 bytes)
        assertThatThrownBy(() -> executor.execute("SELECT * FROM items", 5, 100, 10L))
                .isInstanceOf(ResultTooLargeException.class).hasMessageContaining("byte limit").satisfies(ex -> {
                    ResultTooLargeException tooLarge = (ResultTooLargeException) ex;
                    assertThat(tooLarge.getBytes()).isGreaterThan(10L);
                    assertThat(tooLarge.getMaxBytes()).isEqualTo(10L);
                    assertThat(tooLarge.getDetails()).containsEntry("maxBytes", 10L);
                });
    }

    @Test
    void startupProbeReportsConnected() {
        StartupProbeResult probe = executor.probe();
        assertThat(probe.connected()).isTrue();
        assertThat(probe.readOnlyEnforced()).isTrue();
    }

    @Test
    void syntaxErrorsThrowSQLException() {
        assertThatThrownBy(() -> executor.execute("SELECT * FROM non_existing_table")).isInstanceOf(SQLException.class);
    }

    @Test
    void timeoutThrowsExecutionTimeoutException() throws SQLException {
        DataSource mockDs = mock(DataSource.class);
        Connection mockConn = mock(Connection.class);
        PreparedStatement mockStmt = mock(PreparedStatement.class);

        when(mockDs.getConnection()).thenReturn(mockConn);
        when(mockConn.prepareStatement(anyString())).thenReturn(mockStmt);
        when(mockStmt.executeQuery()).thenThrow(new SQLTimeoutException("Query timed out after 5 seconds"));

        ReadOnlyQueryExecutor queryExecutor = new ReadOnlyQueryExecutor(mockDs, 5, 100, 1024L);

        assertThatThrownBy(() -> queryExecutor.execute("SELECT * FROM items"))
                .isInstanceOf(ExecutionTimeoutException.class).hasMessageContaining("timed out after 5 seconds");
    }

    @Test
    void probeReportsDisconnectedOnBadConnection() {
        JdbcDataSource badDs = new JdbcDataSource();
        badDs.setURL("jdbc:h2:tcp://localhost:9999/nonexistent;CONNECT_TIMEOUT=100");
        badDs.setUser("sa");
        badDs.setPassword("");

        ReadOnlyQueryExecutor badExecutor = new ReadOnlyQueryExecutor(badDs);
        StartupProbeResult probe = badExecutor.probe();

        assertThat(probe.connected()).isFalse();
        assertThat(probe.warning()).contains("Connection probe failed");
    }

    @Test
    void probe_whenTemporaryTableCreationFails_reportsReadOnlyWithoutWarning() throws SQLException {
        DataSource mockDs = mock(DataSource.class);
        Connection mockConn = mock(Connection.class);
        Statement mockStmt = mock(Statement.class);

        when(mockDs.getConnection()).thenReturn(mockConn);
        when(mockConn.createStatement()).thenReturn(mockStmt);
        when(mockStmt.execute("SELECT 1")).thenReturn(true);
        when(mockStmt.execute("CREATE LOCAL TEMPORARY TABLE __nabeh_probe (id INT)"))
                .thenThrow(new SQLException("Permission denied: cannot create table"));

        ReadOnlyQueryExecutor strictExecutor = new ReadOnlyQueryExecutor(mockDs);
        StartupProbeResult probe = strictExecutor.probe();

        assertThat(probe.connected()).isTrue();
        assertThat(probe.writableDetected()).isFalse();
        assertThat(probe.warning()).isNull();
    }

    @Test
    void constructors_withInvalidParameters_fallBackToDefaults() throws SQLException {
        ReadOnlyQueryExecutor fallbackExecutor = new ReadOnlyQueryExecutor(dataSource, -1, -1, -1);
        ExecutionResult result = fallbackExecutor.execute("SELECT 1 AS val");

        assertThat(result.rowCount()).isEqualTo(1);
    }

    @Test
    void probePrivileges_withH2ReadOnlyUrl_doesNotExecuteCreate() throws SQLException {
        // Initialize an in-memory DB first so ACCESS_MODE_DATA=r can open it
        JdbcDataSource initDs = new JdbcDataSource();
        initDs.setURL("jdbc:h2:mem:ro_test;DB_CLOSE_DELAY=-1");
        initDs.setUser("sa");
        initDs.setPassword("");
        try (Connection c = initDs.getConnection();
                Statement s = c.createStatement()) {
            s.execute("CREATE TABLE t (id INT)");
        }

        JdbcDataSource roDs = new JdbcDataSource();
        roDs.setURL("jdbc:h2:mem:ro_test;ACCESS_MODE_DATA=r;DB_CLOSE_DELAY=-1");
        roDs.setUser("sa");
        roDs.setPassword("");

        ReadOnlyQueryExecutor roExecutor = new ReadOnlyQueryExecutor(roDs);
        StartupProbeResult probe = roExecutor.probePrivileges("h2");
        assertThat(probe.connected()).isTrue();
        assertThat(probe.writableDetected()).isFalse();
        assertThat(probe.warning()).isNull();
    }

    @Test
    void execute_withPreCancelledHook_throwsBeforeExecuting() {
        JdbcQueryCancellation cancellation = new JdbcQueryCancellation();
        cancellation.cancel();

        assertThatThrownBy(() -> executor.execute("SELECT * FROM items", 5, 100, 1024L, cancellation))
                .isInstanceOf(ExecutionTimeoutException.class).hasMessageContaining("cancelled");
    }

    @Test
    void execute_withActiveCancellationHook_bindsAndUnbindsStatement() throws SQLException {
        JdbcQueryCancellation cancellation = new JdbcQueryCancellation();
        ExecutionResult result = executor.execute("SELECT 1 AS val", 5, 10, 1024L, cancellation);
        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(cancellation.isCancelled()).isFalse();
    }

    @Test
    void toJsonSafeValue_convertsJdbcTemporalTypesToStrings() {
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(LocalDateTime.of(2025, 1, 2, 3, 4)))
                .isEqualTo("2025-01-02T03:04");
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(LocalDate.of(2025, 1, 2))).isEqualTo("2025-01-02");
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(Date.valueOf("2025-01-02"))).isEqualTo("2025-01-02");
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue("plain")).isEqualTo("plain");
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(null)).isNull();
    }

    @Test
    void execute_withNullSql_throwsNpe() {
        assertThatThrownBy(() -> executor.execute(null)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("sql");
    }

    @Test
    void probePrivileges_postgresDetectsWriteGrants() throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenReturn(rs);
        when(rs.next()).thenReturn(true);
        when(rs.getInt(1)).thenReturn(3);

        StartupProbeResult probe = new ReadOnlyQueryExecutor(ds).probePrivileges("postgresql");
        assertThat(probe.connected()).isTrue();
        assertThat(probe.writableDetected()).isTrue();
        assertThat(probe.warning()).contains("3 write table grants detected");
    }

    @Test
    void probePrivileges_postgresFallsBackToDdlCheckWhenInfoSchemaFails() throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenThrow(new SQLException("no access"));
        when(stmt.execute("CREATE TABLE __nabeh_priv_probe (id INT)")).thenReturn(true);

        StartupProbeResult probe = new ReadOnlyQueryExecutor(ds).probePrivileges("postgresql");
        assertThat(probe.writableDetected()).isTrue();
        assertThat(probe.warning()).contains("DDL CREATE privileges");
    }

    @Test
    void probePrivileges_mysqlDetectsWritableShowGrants() throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery("SHOW GRANTS")).thenReturn(rs);
        when(rs.next()).thenReturn(true, true, false);
        when(rs.getString(1)).thenReturn("GRANT USAGE ON *.* TO 'u'@'%'", "GRANT SELECT, INSERT ON `db`.* TO 'u'@'%'");

        StartupProbeResult probe = new ReadOnlyQueryExecutor(ds).probePrivileges("mysql");
        assertThat(probe.writableDetected()).isTrue();
        assertThat(probe.warning()).contains("MySQL user has write/DDL privileges");
    }

    @Test
    void probePrivileges_mariadbMarksUnknownWhenShowGrantsFails() throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery("SHOW GRANTS")).thenThrow(new SQLException("denied"));

        StartupProbeResult probe = new ReadOnlyQueryExecutor(ds).probePrivileges("mariadb");
        assertThat(probe.privilegeUnknown()).isTrue();
    }

    @Test
    void probePrivileges_h2AdminWithoutReadOnlyModeIsWritable() {
        StartupProbeResult probe = executor.probePrivileges("h2");
        assertThat(probe.writableDetected()).isTrue();
        assertThat(probe.warning()).contains("H2");
    }

    @Test
    void probePrivileges_unsupportedDialectIsUnknown() {
        StartupProbeResult probe = executor.probePrivileges("oracle");
        assertThat(probe.privilegeUnknown()).isTrue();
        assertThat(probe.warning()).contains("oracle");
    }

    @Test
    void toJsonSafeValue_handlesRemainingTemporalTypes() {
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(Time.valueOf("12:34:56"))).isEqualTo("12:34:56");
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(LocalTime.of(12, 34, 56))).isEqualTo("12:34:56");
        Timestamp ts = Timestamp.from(Instant.parse("2025-01-02T03:04:05Z"));
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(ts)).isEqualTo("2025-01-02T03:04:05Z");
        assertThat(ReadOnlyQueryExecutor.toJsonSafeValue(OffsetDateTime.parse("2025-01-02T03:04:05+02:00")))
                .isEqualTo("2025-01-02T03:04:05+02:00");
    }

    @Test
    void probeHasMoreDetectsSentinelWithoutMaterializingOrCountingBytes() throws SQLException {
        // Items has 3 rows; fetch maxRows=2 with probeHasMore=true using LIMIT 3
        ExecutionResult twoRows = executor.execute("SELECT id, name FROM items ORDER BY id LIMIT 3", 5, 2, 1024 * 1024L,
                true, null);
        assertThat(twoRows.rowCount()).isEqualTo(2);
        assertThat(twoRows.hasMore()).isTrue();
        assertThat(twoRows.rows()).hasSize(2);

        // When exact rows <= maxRows, hasMore must be false
        ExecutionResult exact = executor.execute("SELECT id, name FROM items ORDER BY id LIMIT 4", 5, 3, 1024 * 1024L,
                true, null);
        assertThat(exact.rowCount()).isEqualTo(3);
        assertThat(exact.hasMore()).isFalse();

        // Tight maxBytes budget covering 2 rows must NOT fail when probing the 3rd sentinel row
        long exactTwoRowBytes = twoRows.byteCount();
        ExecutionResult exactBudget = executor.execute("SELECT id, name FROM items ORDER BY id LIMIT 3", 5, 2,
                exactTwoRowBytes, true, null);
        assertThat(exactBudget.rowCount()).isEqualTo(2);
        assertThat(exactBudget.hasMore()).isTrue();
    }
}
