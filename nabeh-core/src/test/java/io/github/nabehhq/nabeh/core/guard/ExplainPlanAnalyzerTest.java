package io.github.nabehhq.nabeh.core.guard;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExplainPlanAnalyzerTest {

    private JdbcDataSource dataSource;
    private DefaultExplainPlanAnalyzer analyzer;

    private record MockExplain(Connection connection, Statement statement) {
    }

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:explain_test;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");

        try (Connection conn = dataSource.getConnection();
                Statement stmt = conn.createStatement()) {
            stmt.execute("DROP ALL OBJECTS");
            stmt.execute("CREATE TABLE users (id INT PRIMARY KEY, name VARCHAR(50))");
            stmt.execute("CREATE TABLE orders (id INT, user_id INT, amount DECIMAL(10,2))");
        }

        analyzer = new DefaultExplainPlanAnalyzer();
    }

    @Test
    void throwsOnNullConnection() {
        assertThatThrownBy(() -> analyzer.analyze(null, "SELECT 1", "h2", 1000))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("connection");
    }

    @Test
    void throwsOnNullSql() {
        Connection conn = mock(Connection.class);
        assertThatThrownBy(() -> analyzer.analyze(conn, null, "h2", 1000)).isInstanceOf(NullPointerException.class)
                .hasMessageContaining("sql");
    }

    @Test
    void throwsOnNullDialect() {
        Connection conn = mock(Connection.class);
        assertThatThrownBy(() -> analyzer.analyze(conn, "SELECT 1", null, 1000))
                .isInstanceOf(NullPointerException.class).hasMessageContaining("dialect");
    }

    @Test
    void analyzesH2PlanAndDetectsTableScan() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            ExplainPlanAnalyzer.ExplainAnalysis analysis = analyzer.analyze(conn,
                    "SELECT * FROM orders WHERE amount > 100", "h2", 1000);

            assertThat(analysis).isNotNull();
            assertThat(analysis.rawPlan()).containsIgnoringCase("orders");
            assertThat(analysis.warnings()).anyMatch(w -> w.contains("table scan") || w.contains("scan"));
            assertThat(analysis.runaway()).isFalse();
        }
    }

    @Test
    void flagsRunawayQueryWhenEstimatesExceedThreshold() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            ExplainPlanAnalyzer.ExplainAnalysis analysis = analyzer.analyze(conn, "SELECT * FROM orders", "h2", -1);

            assertThat(analysis.runaway()).isTrue();
        }
    }

    @Test
    void handlesNonSupportingDialectOrQueryFailureGracefully() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            ExplainPlanAnalyzer.ExplainAnalysis analysis = analyzer.analyze(conn,
                    "SELECT nonexistent_col FROM non_existent_table", "h2", 1000);

            assertThat(analysis.status()).isEqualTo(ExplainPlanAnalyzer.Status.FAILED);
            assertThat(analysis.failed()).isTrue();
            assertThat(analysis.runaway()).isFalse();
            assertThat(analysis.warnings()).anyMatch(w -> w.contains("EXPLAIN execution failed"));
        }
    }

    @Test
    void unknownColumnFailureIsTreatedAsSyntaxOrSchemaError() {
        ExplainPlanAnalyzer.ExplainAnalysis withState = ExplainPlanAnalyzer.ExplainAnalysis.failed(List
                .of("EXPLAIN execution failed or unsupported: Unknown column 'invoices.created_at' in 'field list'"),
                "42S22");
        ExplainPlanAnalyzer.ExplainAnalysis warningOnly = ExplainPlanAnalyzer.ExplainAnalysis.failed(List
                .of("EXPLAIN execution failed or unsupported: Unknown column 'invoices.created_at' in 'field list'"));

        assertThat(withState.isSyntaxOrSchemaError()).isTrue();
        assertThat(warningOnly.isSyntaxOrSchemaError()).isTrue();
    }

    @Test
    void analyzesH2ExplainPlanWithScanCount() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("TABLE SCAN scanCount: 150");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(), "SELECT * FROM orders", "h2",
                1000);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.OK);
        assertThat(result.estimatedRows()).isEqualTo(150);
        assertThat(result.warnings()).anyMatch(w -> w.contains("table scan"));
        assertThat(result.rawPlan()).contains("TABLE SCAN");
    }

    @Test
    void detectsRunawayQueryWhenEstimatedRowsExceedMax() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("TABLE SCAN scanCount: 50000");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(), "SELECT * FROM orders", "h2",
                1000);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.RUNAWAY);
        assertThat(result.estimatedRows()).isEqualTo(50000);
    }

    @Test
    void runawayStatusWhenMaxEstimatedRowsIsNegative() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("TABLE SCAN scanCount: 10");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(), "SELECT * FROM orders", "h2",
                -1);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.RUNAWAY);
    }

    @Test
    void parsesRowsPatternForPostgresStylePlan() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("Seq Scan on orders  (rows=200)");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(), "SELECT * FROM orders",
                "postgresql", 1000);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.OK);
        assertThat(result.estimatedRows()).isEqualTo(200);
        assertThat(result.warnings()).anyMatch(w -> w.contains("full table scan"));
    }

    @Test
    void detectsFullTableScanWarning() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("Type: ALL");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(), "SELECT * FROM orders",
                "mysql", 1000);

        assertThat(result.warnings()).anyMatch(w -> w.contains("full table scan"));
    }

    @Test
    void usesPostgresExplainFormat() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("Seq Scan on orders");

        analyzer.analyze(mock.connection(), "SELECT * FROM orders", "postgres", 1000);

        verify(mock.statement()).executeQuery("EXPLAIN (FORMAT TEXT) SELECT * FROM orders");
    }

    @Test
    void usesStandardExplainFormatForH2() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("TABLE SCAN");

        analyzer.analyze(mock.connection(), "SELECT * FROM orders", "h2", 1000);

        verify(mock.statement()).executeQuery("EXPLAIN SELECT * FROM orders");
    }

    @Test
    void handlesMultiColumnExplainOutput() throws SQLException {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);

        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(3);
        when(meta.getColumnLabel(1)).thenReturn("id");
        when(meta.getColumnLabel(2)).thenReturn("select_type");
        when(meta.getColumnLabel(3)).thenReturn("table");
        when(rs.next()).thenReturn(true, false);
        when(rs.getString(1)).thenReturn("1");
        when(rs.getString(2)).thenReturn("SIMPLE");
        when(rs.getString(3)).thenReturn("orders");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(conn, "SELECT * FROM orders", "mysql", 1000);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.OK);
        assertThat(result.rawPlan()).contains("id: 1", "select_type: SIMPLE", "table: orders");
    }

    @Test
    void returnsFailedStatusOnSQLException() throws SQLException {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);

        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenThrow(new SQLException("Table not found: ORDERS", "42S02"));

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(conn, "SELECT * FROM orders", "h2", 1000);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.FAILED);
        assertThat(result.warnings()).anyMatch(w -> w.contains("EXPLAIN execution failed"));
        assertThat(result.sqlState()).isEqualTo("42S02");
    }

    @Test
    void handlesZeroEstimatedRowsAsOk() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("INDEX SCAN");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(), "SELECT * FROM orders", "h2",
                100);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.OK);
        assertThat(result.estimatedRows()).isZero();
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void detectsH2UnboundedPrimaryKeyScanAsFullTableScan() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("/* PUBLIC.PRIMARY_KEY_8 */", "/* index sorted */");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(),
                "SELECT * FROM orders WHERE status = 'PAID' ORDER BY order_id ASC", "h2", 1000);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.OK);
        assertThat(result.warnings()).anyMatch(w -> w.contains("full table scan"));
    }

    @Test
    void doesNotWarnForH2IndexedPrimaryKeyLookup() throws SQLException {
        MockExplain mock = mockSingleColumnExplain("/* PUBLIC.PRIMARY_KEY_8: ORDER_ID = 1 */", "/* index sorted */");

        ExplainPlanAnalyzer.ExplainAnalysis result = analyzer.analyze(mock.connection(),
                "SELECT * FROM orders WHERE order_id = 1 ORDER BY order_id ASC", "h2", 1000);

        assertThat(result.status()).isEqualTo(ExplainPlanAnalyzer.Status.OK);
        assertThat(result.warnings()).isEmpty();
    }

    private static MockExplain mockSingleColumnExplain(String... lines) throws SQLException {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData meta = mock(ResultSetMetaData.class);

        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.executeQuery(anyString())).thenReturn(rs);
        when(rs.getMetaData()).thenReturn(meta);
        when(meta.getColumnCount()).thenReturn(1);

        AtomicInteger idx = new AtomicInteger(0);
        when(rs.next()).thenAnswer(inv -> idx.getAndIncrement() < lines.length);
        when(rs.getString(1)).thenAnswer(inv -> lines[idx.get() - 1]);
        return new MockExplain(conn, stmt);
    }
}
