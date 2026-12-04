package io.github.nabehhq.nabeh.core.guard;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Standard implementation of {@link ExplainPlanAnalyzer} supporting H2, PostgreSQL, and MySQL dialects.
 */
public class DefaultExplainPlanAnalyzer implements ExplainPlanAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(DefaultExplainPlanAnalyzer.class);
    private static final Pattern SCAN_COUNT_PATTERN = Pattern.compile("scanCount:\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROWS_PATTERN = Pattern.compile("rows(?:=|:)?\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern H2_FULL_PK_SCAN = Pattern.compile("/\\*\\s*[^:*]+\\.primary_key_[^:*]+\\*/",
            Pattern.CASE_INSENSITIVE);

    @Override
    public ExplainAnalysis analyze(Connection connection, String sql, String dialect, long maxEstimatedRows) {
        Objects.requireNonNull(connection, "connection must not be null");
        Objects.requireNonNull(sql, "sql must not be null");
        Objects.requireNonNull(dialect, "dialect must not be null");

        String explainPrefix = switch (dialect.toLowerCase(Locale.ROOT)) {
            case "postgres", "postgresql" -> "EXPLAIN (FORMAT TEXT) ";
            case "mysql" -> "EXPLAIN ";
            default -> "EXPLAIN ";
        };

        String explainSql = explainPrefix + sql;
        StringBuilder planBuilder = new StringBuilder();

        try (Statement stmt = connection.createStatement();
                ResultSet rs = stmt.executeQuery(explainSql)) {
            ResultSetMetaData meta = rs.getMetaData();
            int colCount = meta.getColumnCount();
            while (rs.next()) {
                if (colCount == 1) {
                    planBuilder.append(rs.getString(1)).append("\n");
                } else {
                    for (int i = 1; i <= colCount; i++) {
                        planBuilder.append(meta.getColumnLabel(i)).append(": ").append(rs.getString(i)).append(" ");
                    }
                    planBuilder.append("\n");
                }
            }
        } catch (SQLException e) {
            String sqlState = e.getSQLState();
            if (sqlState == null || sqlState.startsWith("08")) {
                log.warn("EXPLAIN failed on connection for dialect '{}' (SQLState={})", dialect, sqlState);
            } else {
                log.info("EXPLAIN rejected or unsupported for dialect '{}' (SQLState={}): {}", dialect, sqlState,
                        SqlLiteralMasker.mask(sql));
            }
            log.debug("EXPLAIN failure detail: {}", e.getMessage());
            return ExplainAnalysis.failed(List.of("EXPLAIN execution failed or unsupported: " + e.getMessage()),
                    e.getSQLState());
        }

        String rawPlan = planBuilder.toString();
        List<String> warnings = new ArrayList<>();
        long estimatedRows = 0;

        Matcher scanMatcher = SCAN_COUNT_PATTERN.matcher(rawPlan);
        if (scanMatcher.find()) {
            try {
                estimatedRows = Long.parseLong(scanMatcher.group(1));
            } catch (NumberFormatException ignored) {
            }
        } else {
            Matcher rowsMatcher = ROWS_PATTERN.matcher(rawPlan);
            if (rowsMatcher.find()) {
                try {
                    estimatedRows = Long.parseLong(rowsMatcher.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        String lowerPlan = rawPlan.toLowerCase(Locale.ROOT);
        if (lowerPlan.contains("tablescan") || lowerPlan.contains("table scan") || lowerPlan.contains("seq scan")
                || lowerPlan.contains("type: all") || H2_FULL_PK_SCAN.matcher(rawPlan).find()) {
            warnings.add("Query execution plan indicates a full table scan; consider checking indexed filter columns.");
        }

        boolean runaway = (maxEstimatedRows < 0) || (maxEstimatedRows > 0 && estimatedRows > maxEstimatedRows);
        Status status = runaway ? Status.RUNAWAY : Status.OK;

        return new ExplainAnalysis(status, estimatedRows, rawPlan, warnings);
    }
}
