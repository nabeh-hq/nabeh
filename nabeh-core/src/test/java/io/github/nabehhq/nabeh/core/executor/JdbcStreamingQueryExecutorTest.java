package io.github.nabehhq.nabeh.core.executor;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.api.ReportRowLimitExceededException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JdbcStreamingQueryExecutorTest {

    private JdbcStreamingQueryExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new JdbcStreamingQueryExecutor();
    }

    @Test
    void rejectsH2Dialect() throws SQLException {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:streaming_test;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        // Initialize the table
        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute("CREATE TABLE items (id INT PRIMARY KEY, name VARCHAR(50))");
            stmt.execute("INSERT INTO items VALUES (1, 'A')");
        }

        StreamLimits limits = new StreamLimits(100, 1000, Duration.ofSeconds(30), Instant.now().plusSeconds(60));

        assertThatThrownBy(() -> executor.stream(dataSource, "SELECT id, name FROM items", limits, rows -> {
        }, QueryCancellation.noop())).isInstanceOf(DialectNotSupportedException.class).hasMessageContaining("H2");
    }

    @Test
    void throwsOnNullDataSource() {
        assertThatThrownBy(() -> executor.stream(null, "SELECT 1", streamLimits(), rows -> {
        }, QueryCancellation.noop())).isInstanceOf(NullPointerException.class).hasMessageContaining("dataSource");
    }

    @Test
    void throwsOnNullSql() throws SQLException {
        DataSource ds = mock(DataSource.class);
        assertThatThrownBy(() -> executor.stream(ds, null, streamLimits(), rows -> {
        }, QueryCancellation.noop())).isInstanceOf(NullPointerException.class).hasMessageContaining("sql");
    }

    @Test
    void throwsOnNullLimits() throws SQLException {
        DataSource ds = mock(DataSource.class);
        assertThatThrownBy(() -> executor.stream(ds, "SELECT 1", null, rows -> {
        }, QueryCancellation.noop())).isInstanceOf(NullPointerException.class).hasMessageContaining("limits");
    }

    @Test
    void throwsOnNullConsumer() throws SQLException {
        DataSource ds = mock(DataSource.class);
        assertThatThrownBy(() -> executor.stream(ds, "SELECT 1", streamLimits(), null, QueryCancellation.noop()))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("consumer");
    }

    @Test
    void throwsOnNullCancellation() throws SQLException {
        DataSource ds = mock(DataSource.class);
        assertThatThrownBy(() -> executor.stream(ds, "SELECT 1", streamLimits(), rows -> {
        }, null)).isInstanceOf(NullPointerException.class).hasMessageContaining("cancellation");
    }

    @Test
    void throwsWhenAlreadyCancelled() {
        QueryCancellation preCancelled = new QueryCancellation() {
            @Override
            public boolean isCancelled() {
                return true;
            }

            @Override
            public void cancel() {
            }
        };

        assertThatThrownBy(() -> executor.stream(mock(DataSource.class), "SELECT 1", streamLimits(), rows -> {
        }, preCancelled)).isInstanceOf(ExecutionTimeoutException.class).hasMessageContaining("cancelled");
    }

    @Test
    void streamsRowsSuccessfullyWithMockedPostgresAndCommits() throws SQLException, IOException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);

        when(conn.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(dbMeta.getURL()).thenReturn("jdbc:postgresql://localhost/test");

        when(ds.getConnection()).thenReturn(conn);
        Statement sessionStmt = mock(Statement.class);
        when(conn.createStatement()).thenReturn(sessionStmt);
        when(conn.prepareStatement(anyString(), eq(ResultSet.TYPE_FORWARD_ONLY), eq(ResultSet.CONCUR_READ_ONLY)))
                .thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);

        when(rs.next()).thenReturn(true, true, true, false);

        ResultSetMetaData meta = mock(ResultSetMetaData.class);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(2);
        when(meta.getColumnLabel(1)).thenReturn("ID");
        when(meta.getColumnLabel(2)).thenReturn("NAME");
        when(meta.getColumnTypeName(1)).thenReturn("INTEGER");
        when(meta.getColumnTypeName(2)).thenReturn("VARCHAR");

        when(rs.getObject(1)).thenReturn(1L, 2L, 3L);
        when(rs.getObject(2)).thenReturn("A", "B", "C");

        AtomicInteger rowCount = new AtomicInteger(0);
        AtomicBoolean streamCalled = new AtomicBoolean(false);

        StreamLimits limits = new StreamLimits(100, 1000, Duration.ofSeconds(30), Instant.now().plusSeconds(60));

        executor.stream(ds, "SELECT id, name FROM items", limits, rows -> {
            streamCalled.set(true);
            while (rows.next()) {
                rowCount.incrementAndGet();
                Object id = rows.getObject(1);
                Object name = rows.getObject(2);
                assertThat(id).isNotNull();
                assertThat(name).isNotNull();
            }
        }, QueryCancellation.noop());

        assertThat(streamCalled.get()).isTrue();
        assertThat(rowCount.get()).isEqualTo(3);
        verify(conn).setAutoCommit(false);
        verify(stmt).setFetchSize(100);
        verify(stmt).setMaxRows(1001);
        verify(conn).commit();
        verify(conn, never()).rollback();
        verify(conn).setAutoCommit(true);
    }

    @Test
    void midStreamCancellationCancelsStatementRollsBackAndUnbinds() throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);

        when(conn.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(dbMeta.getURL()).thenReturn("jdbc:postgresql://localhost/test");
        when(ds.getConnection()).thenReturn(conn);
        Statement sessionStmt = mock(Statement.class);
        when(conn.createStatement()).thenReturn(sessionStmt);
        when(conn.prepareStatement(anyString(), eq(ResultSet.TYPE_FORWARD_ONLY), eq(ResultSet.CONCUR_READ_ONLY)))
                .thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);
        when(rs.next()).thenReturn(true, true);

        JdbcQueryCancellation cancellation = new JdbcQueryCancellation();
        StreamLimits limits = streamLimits();

        assertThatThrownBy(() -> executor.stream(ds, "SELECT id FROM items", limits, rows -> {
            assertThat(rows.next()).isTrue();
            cancellation.cancel();
            rows.next();
        }, cancellation)).isInstanceOf(SQLTimeoutException.class).hasMessageContaining("cancelled");

        verify(stmt, times(1)).cancel();
        verify(conn).rollback();
        verify(conn, never()).commit();
        verify(conn).setAutoCommit(true);

        // Calling cancel again after stream returns must not touch the closed/unbound statement
        cancellation.cancel();
        verify(stmt, times(1)).cancel();
    }

    @Test
    void streamsWithMysqlDialectAndEnforcesRowStreamContracts() throws SQLException, IOException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);

        when(conn.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getDatabaseProductName()).thenReturn("MySQL");
        when(dbMeta.getURL()).thenReturn("jdbc:mysql://localhost/test");
        when(ds.getConnection()).thenReturn(conn);
        Statement sessionStmt = mock(Statement.class);
        when(conn.createStatement()).thenReturn(sessionStmt);
        when(conn.prepareStatement(anyString(), eq(ResultSet.TYPE_FORWARD_ONLY), eq(ResultSet.CONCUR_READ_ONLY)))
                .thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);
        when(meta.getColumnLabel(1)).thenReturn("ID");
        when(meta.getColumnTypeName(1)).thenReturn("BIGINT");
        when(rs.next()).thenReturn(true, false);
        when(rs.getObject(1)).thenReturn(42L);

        JdbcQueryCancellation cancellation = new JdbcQueryCancellation();
        StreamLimits limits = new StreamLimits(500, 2, Duration.ZERO, Instant.now().plusSeconds(60));

        executor.stream(ds, "SELECT id FROM items", limits, rows -> {
            assertThat(rows.columnCount()).isEqualTo(1);
            assertThat(rows.columnLabel(1)).isEqualTo("ID");
            assertThat(rows.columnTypeName(1)).isEqualTo("BIGINT");
            assertThatThrownBy(() -> rows.getObject(1)).isInstanceOf(SQLException.class);
            assertThat(rows.next()).isTrue();
            assertThat(rows.getObject(1)).isEqualTo(42L);
            assertThat(rows.next()).isFalse();
            rows.close();
            assertThatThrownBy(() -> rows.getObject(1)).isInstanceOf(SQLException.class);
        }, cancellation);

        verify(stmt).setFetchSize(Integer.MIN_VALUE);
        verify(stmt).setMaxRows(3);
        verify(stmt).setQueryTimeout(300);
        verify(conn, never()).setAutoCommit(false);
    }

    @Test
    void postgresStreamEnforcesRowCapAndRollsBackOnError() throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);

        when(conn.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(dbMeta.getURL()).thenReturn("jdbc:postgresql://localhost/test");
        when(ds.getConnection()).thenReturn(conn);
        Statement sessionStmt = mock(Statement.class);
        when(conn.createStatement()).thenReturn(sessionStmt);
        when(conn.prepareStatement(anyString(), eq(ResultSet.TYPE_FORWARD_ONLY), eq(ResultSet.CONCUR_READ_ONLY)))
                .thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);
        when(rs.next()).thenReturn(true, true, true);

        StreamLimits rowCapLimits = new StreamLimits(250, 1, Duration.ofSeconds(15), Instant.now().plusSeconds(60));

        assertThatThrownBy(() -> executor.stream(ds, "SELECT id FROM items", rowCapLimits, rows -> {
            assertThat(rows.next()).isTrue();
            rows.next(); // 2nd row exceeds maxRows=1
        }, new JdbcQueryCancellation())).isInstanceOf(ReportRowLimitExceededException.class);

        verify(conn).setAutoCommit(false);
        verify(stmt).setFetchSize(250);
        verify(stmt).setQueryTimeout(15);
        verify(conn).rollback();
        verify(conn).setAutoCommit(true);
    }

    @Test
    void rowStreamThrowsTimeoutWhenDeadlineExceeded() throws SQLException {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData dbMeta = mock(DatabaseMetaData.class);
        PreparedStatement stmt = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);

        when(conn.getMetaData()).thenReturn(dbMeta);
        when(dbMeta.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(dbMeta.getURL()).thenReturn("jdbc:postgresql://localhost/test");
        when(ds.getConnection()).thenReturn(conn);
        Statement sessionStmt = mock(Statement.class);
        when(conn.createStatement()).thenReturn(sessionStmt);
        when(conn.prepareStatement(anyString(), eq(ResultSet.TYPE_FORWARD_ONLY), eq(ResultSet.CONCUR_READ_ONLY)))
                .thenReturn(stmt);
        when(stmt.executeQuery()).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);

        StreamLimits expiredLimits = new StreamLimits(250, 10, Duration.ofSeconds(15), Instant.now().minusSeconds(5));
        assertThatThrownBy(() -> executor.stream(ds, "SELECT id FROM items", expiredLimits, rows -> {
            rows.next();
        }, QueryCancellation.noop())).isInstanceOf(SQLTimeoutException.class).hasMessageContaining("deadline");
    }

    private StreamLimits streamLimits() {
        return new StreamLimits(100, 1000, Duration.ofSeconds(30), Instant.now().plusSeconds(60));
    }
}
