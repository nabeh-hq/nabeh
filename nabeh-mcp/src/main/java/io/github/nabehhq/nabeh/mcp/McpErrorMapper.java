package io.github.nabehhq.nabeh.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QueryExecutionFailedException;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.ResultTooLargeException;
import io.github.nabehhq.nabeh.api.SemanticLayerException;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.TooManyConcurrentQueriesException;
import io.github.nabehhq.nabeh.api.TooManyRowsException;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;

/**
 * Rewrites {@link NabehException}s into the structured JSON error envelope that MCP clients receive as tool-error text.
 * The text is the only machine-readable channel MCP leaves for errors, so the envelope carries the code, retryability,
 * details, and an actionable hint.
 */
public class McpErrorMapper {

    private static final Set<String> RETRYABLE = Set.of("TOO_MANY_CONCURRENT_QUERIES", "EXECUTION_TIMEOUT",
            "RATE_LIMITED", "LLM_UNAVAILABLE", "QUERY_CANCELLED");

    public McpToolException map(RuntimeException ex) {
        if (ex instanceof UnauthenticatedException) {
            return envelope("UNAUTHENTICATED", ex.getMessage(), false, Map.of(),
                    "Authenticate to the MCP endpoint and retry.", ex);
        }
        if (ex instanceof NabehException nabeh) {
            return mapNabeh(nabeh);
        }
        return envelope("INTERNAL_ERROR", safeMessage(ex), false, Map.of(),
                "Retry once; if it persists, inspect the server log.", ex);
    }

    private McpToolException mapNabeh(NabehException ex) {
        String code = ex.getErrorCode();
        Map<String, Object> details = new LinkedHashMap<>(ex.getDetails());
        String hint = hintFor(code, details);
        Boolean retryableOverride = null;

        if (ex instanceof GuardRejectedException guard) {
            List<Map<String, Object>> violations = violations(guard.getViolations());
            details.put("violations", violations);
            for (String violationCode : List.of("LIMIT_EXCEEDS_CAP", "EXPLAIN_RUNAWAY_SCAN", "EXPLAIN_UNAVAILABLE")) {
                if (guard.getViolations().stream().anyMatch(v -> violationCode.equals(v.code()))) {
                    code = violationCode;
                    break;
                }
            }
            hint = hintFor(code, details);
        } else if (ex instanceof ResultTooLargeException tooLarge) {
            details.putIfAbsent("bytes", tooLarge.getBytes());
            details.putIfAbsent("maxBytes", tooLarge.getMaxBytes());
            code = "RESULT_TOO_LARGE";
            hint = hintFor(code, details);
        } else if (ex instanceof TooManyRowsException tooMany) {
            details.putIfAbsent("maxRows", tooMany.getLimit());
            code = "TOO_MANY_ROWS";
            hint = hintFor(code, details);
        } else if (ex instanceof TooManyConcurrentQueriesException tooMany) {
            details.putIfAbsent("maxConcurrent", tooMany.getMaxConcurrent());
        } else if (ex instanceof QueryExecutionFailedException failure) {
            code = failure.getErrorCode();
            retryableOverride = failure.isRetryable();
            hint = failure.isRetryable()
                    ? "Retry after a short backoff; the database was unavailable or the statement was interrupted."
                    : "Check table and column names with get-schema; the database rejected this statement.";
        } else if (ex instanceof QuestionRejectedException || ex instanceof InvalidSqlException
                || ex instanceof SemanticLayerException) {
            code = ex.getErrorCode();
        } else if (ex instanceof ExecutionTimeoutException) {
            code = ex.getErrorCode();
        } else if (ex instanceof LlmUnavailableException) {
            code = ex.getErrorCode();
        } else if (ex instanceof InvalidCursorException || ex instanceof CursorExpiredException) {
            code = ex.getErrorCode();
            hint = hintFor(code, details);
        } else if (ex instanceof PaginationBudgetExceededException budget) {
            details.putIfAbsent("maxPages", budget.getMaxConsecutivePages());
            code = ex.getErrorCode();
            hint = hintFor(code, details);
        }

        boolean retryable = retryableOverride != null ? retryableOverride : RETRYABLE.contains(code);
        return envelope(code, ex.getMessage(), retryable, details, hint, ex);
    }

    private static List<Map<String, Object>> violations(List<SqlViolation> violations) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (SqlViolation violation : violations) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", violation.code());
            item.put("message", violation.message());
            item.put("offendingToken", violation.offendingToken());
            result.add(item);
        }
        return result;
    }

    private static String hintFor(String code, Map<String, Object> details) {
        Object maxRows = details.get("maxRows");
        return switch (code) {
            case "TOO_MANY_ROWS" -> "Add a WHERE clause, aggregate the data, or add LIMIT "
                    + (maxRows != null ? maxRows : "the cap") + " (or less), then call the tool again.";
            case "LIMIT_EXCEEDS_CAP" ->
                    "Lower the explicit LIMIT to " + (maxRows != null ? maxRows : "the cap") + " or less.";
            case "SQL_TOO_LONG" -> "Shorten the SQL statement; the server rejects oversized input.";
            case "INVALID_SQL" -> "Send one non-blank SELECT statement.";
            case "GUARD_REJECTED" ->
                    "Fix the reported guard violations; find allowed tables and columns with get-schema.";
            case "EXPLAIN_RUNAWAY_SCAN" ->
                    "Narrow the query with a selective WHERE clause or aggregate before returning rows.";
            case "EXPLAIN_UNAVAILABLE" -> "Simplify the SQL; the database could not produce a query plan.";
            case "RESULT_TOO_LARGE" -> "Select fewer or narrower columns, or aggregate the result.";
            case "COUNT_FAILED" ->
                    "Add an explicit LIMIT of the configured cap or less to skip the count probe, or use count-check=auto.";
            case "RUN_SQL_DISABLED" -> "The operator disabled run-sql (nabeh.run-sql.enabled=false). Use ask instead.";
            case "ANSWER_FORCED_OFF" ->
                    "The operator disabled answer synthesis (nabeh.answer.enabled=false). Omit synthesizeAnswer or set it to false.";
            case "TOO_MANY_CONCURRENT_QUERIES" -> "Retry after a short backoff; the database query slots are full.";
            case "EXECUTION_TIMEOUT" -> "Narrow the query so it completes within the statement timeout.";
            case "RATE_LIMITED" -> "Retry after the reported retryAfterSeconds.";
            case "FORBIDDEN" -> "Use a caller granted the required authority for this tool group.";
            case "UNAUTHENTICATED" -> "Authenticate to the MCP endpoint and retry.";
            case "QUERY_CANCELLED" -> "Retry if the result is still needed.";
            case "INVALID_REQUEST" -> "Provide either `question` or a valid `cursor` token (never both).";
            case "INVALID_CURSOR" ->
                    "Provide either `question` or a valid `nextCursor`/`prevCursor` token from a prior `ask` call.";
            case "CURSOR_EXPIRED" ->
                    "The pagination cursor expired. Re-run the original `question` (or narrow with filters) to start a fresh result set.";
            case "PAGINATION_BUDGET_EXCEEDED" ->
                    "Too many consecutive page fetches for one query. Summarize results so far or ask the user before querying further.";
            default -> "Inspect the error code and message; retry only when retryable is true.";
        };
    }

    private McpToolException envelope(String code, String message, boolean retryable, Map<String, Object> details,
            String hint, RuntimeException cause) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("code", code);
        envelope.put("message", message != null ? message : code);
        envelope.put("retryable", retryable);
        envelope.put("details", details);
        envelope.put("hint", hint);
        String json = Json.write(envelope);
        return new McpToolException(json, message != null ? message : code, cause);
    }

    private static String safeMessage(RuntimeException ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    /**
     * Carrier for the already-serialized envelope. The JSON is the exception message so MCP's error text is the
     * envelope; the root cause text stays human-readable.
     */
    public static final class McpToolException extends RuntimeException {
        public McpToolException(String envelopeJson, String humanMessage, RuntimeException cause) {
            super(envelopeJson, cause != null ? cause : new RuntimeException(humanMessage));
        }
    }
}
