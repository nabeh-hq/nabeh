package io.github.nabehhq.nabeh.mcp;

import java.sql.SQLNonTransientException;
import java.sql.SQLTransientException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QueryExecutionFailedException;
import io.github.nabehhq.nabeh.api.ResultTooLargeException;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;

import static org.assertj.core.api.Assertions.assertThat;

class McpErrorMapperTest {

    private final McpErrorMapper mapper = new McpErrorMapper();

    @Test
    void mapsGuardRejectionWithViolations() {
        McpErrorMapper.McpToolException mapped = mapper.map(new GuardRejectedException("Select * is not allowed",
                "SELECT * FROM orders", List.of(new SqlViolation("SELECT_STAR", "Select * is not allowed", "*"))));

        assertThat(mapped).hasMessageContaining("\"code\":\"GUARD_REJECTED\"");
        assertThat(mapped).hasMessageContaining("\"retryable\":false");
        assertThat(mapped).hasMessageContaining("\"violations\"");
        assertThat(mapped).hasMessageContaining("SELECT_STAR");
    }

    @Test
    void mapsResultTooLargeWithByteCounts() {
        McpErrorMapper.McpToolException mapped = mapper
                .map(new ResultTooLargeException("Result set exceeded byte limit of 1024 bytes", 2048, 1024));

        assertThat(mapped).hasMessageContaining("\"code\":\"RESULT_TOO_LARGE\"");
        assertThat(mapped).hasMessageContaining("\"bytes\":2048");
        assertThat(mapped).hasMessageContaining("\"maxBytes\":1024");
    }

    @Test
    void mapsTooManyRowsWithCap() {
        McpErrorMapper.McpToolException mapped = mapper
                .map(new NabehException("TOO_MANY_ROWS", "too many", Map.of("maxRows", 100, "count", 101)));

        assertThat(mapped).hasMessageContaining("\"code\":\"TOO_MANY_ROWS\"");
        assertThat(mapped).hasMessageContaining("\"maxRows\":100");
        assertThat(mapped).hasMessageContaining("LIMIT 100");
    }

    @Test
    void mapsAnswerForcedOffWithRemediationHint() {
        McpErrorMapper.McpToolException mapped = mapper.map(
                new NabehException("ANSWER_FORCED_OFF", "Answer synthesis was requested but the operator disabled it",
                        Map.of("property", "nabeh.answer.enabled")));

        assertThat(mapped).hasMessageContaining("\"code\":\"ANSWER_FORCED_OFF\"");
        assertThat(mapped).hasMessageContaining("nabeh.answer.enabled");
    }

    @Test
    void mapsTransientQueryExecutionFailureAsRetryable() {
        McpErrorMapper.McpToolException mapped = mapper
                .map(new QueryExecutionFailedException("Database query execution failed: connection reset",
                        new SQLTransientException("connection reset"), true, "DRV01"));

        assertThat(mapped).hasMessageContaining("\"code\":\"QUERY_EXECUTION_FAILED\"");
        assertThat(mapped).hasMessageContaining("\"retryable\":true");
        assertThat(mapped).hasMessageContaining("\"sqlState\":\"DRV01\"");
        assertThat(mapped).hasMessageContaining("Retry after a short backoff");
    }

    @Test
    void mapsNonTransientQueryExecutionFailureAsNotRetryable() {
        McpErrorMapper.McpToolException mapped = mapper
                .map(new QueryExecutionFailedException("Database query execution failed: unknown column",
                        new SQLNonTransientException("unknown column"), false, "DRV02"));

        assertThat(mapped).hasMessageContaining("\"code\":\"QUERY_EXECUTION_FAILED\"");
        assertThat(mapped).hasMessageContaining("\"retryable\":false");
        assertThat(mapped).hasMessageContaining("get-schema");
    }

    @Test
    void mapsUnauthenticatedBeforeGenericNabehHandling() {
        McpErrorMapper.McpToolException mapped = mapper.map(new UnauthenticatedException("Authentication required"));

        assertThat(mapped).hasMessageContaining("\"code\":\"UNAUTHENTICATED\"");
        assertThat(mapped).hasMessageContaining("\"retryable\":false");
    }

    @Test
    void mapsUnknownRuntimeExceptionToInternalError() {
        McpErrorMapper.McpToolException mapped = mapper.map(new IllegalStateException("boom"));

        assertThat(mapped).hasMessageContaining("\"code\":\"INTERNAL_ERROR\"");
        assertThat(mapped).hasMessageContaining("boom");
    }
}
