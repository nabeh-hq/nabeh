package io.github.nabehhq.nabeh.web;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.nabehhq.nabeh.api.CursorExpiredException;
import io.github.nabehhq.nabeh.api.ExecutionTimeoutException;
import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.InvalidCursorException;
import io.github.nabehhq.nabeh.api.InvalidSqlException;
import io.github.nabehhq.nabeh.api.LlmUnavailableException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.PaginationBudgetExceededException;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.ResultTooLargeException;
import io.github.nabehhq.nabeh.api.SemanticLayerException;
import io.github.nabehhq.nabeh.api.TooManyConcurrentQueriesException;
import io.github.nabehhq.nabeh.api.TooManyRowsException;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import io.github.nabehhq.nabeh.history.ChatHistorySignals;

/**
 * Global exception handler for Nabeh web endpoints. Returns RFC 7807 {@link ProblemDetail} responses without leaking
 * raw SQL, tokens, or schema internals.
 */
@RestControllerAdvice(assignableTypes = NabehChatController.class)
public class NabehChatControllerAdvice {

    private static final Logger log = LoggerFactory.getLogger(NabehChatControllerAdvice.class);

    @ExceptionHandler(UnauthenticatedException.class)
    public ResponseEntity<ProblemDetail> handleUnauthenticated(UnauthenticatedException ex) {
        log.warn("Unauthenticated request: {}", ex.getMessage());
        return createResponse(HttpStatus.UNAUTHORIZED, ex.getErrorCode(),
                "Authentication is required to access this resource", ex.getDetails());
    }

    @ExceptionHandler(QuestionRejectedException.class)
    public ResponseEntity<ProblemDetail> handleQuestionRejected(QuestionRejectedException ex) {
        log.warn("Question rejected: {}", ex.getMessage());
        String safeMessage = "The question exceeds the maximum permitted length";
        if (QuestionRejectedException.MUTATIVE_INTENT.equals(ex.getErrorCode())) {
            safeMessage = QuestionRejectedException.MUTATIVE_INTENT_MESSAGE;
        }
        return createResponse(HttpStatus.BAD_REQUEST, ex.getErrorCode(), safeMessage, ex.getDetails());
    }

    @ExceptionHandler(InvalidCursorException.class)
    public ResponseEntity<ProblemDetail> handleInvalidCursor(InvalidCursorException ex) {
        log.warn("Invalid pagination cursor: {}", ex.getMessage());
        return createResponse(HttpStatus.BAD_REQUEST, ex.getErrorCode(), "The pagination cursor is invalid",
                ex.getDetails());
    }

    @ExceptionHandler(CursorExpiredException.class)
    public ResponseEntity<ProblemDetail> handleCursorExpired(CursorExpiredException ex) {
        log.warn("Expired pagination cursor: {}", ex.getMessage());
        return createResponse(HttpStatus.GONE, ex.getErrorCode(), "The pagination cursor has expired", ex.getDetails());
    }

    @ExceptionHandler(PaginationBudgetExceededException.class)
    public ResponseEntity<ProblemDetail> handlePaginationBudgetExceeded(PaginationBudgetExceededException ex) {
        log.warn("Pagination budget exceeded: maxPages={}", ex.getMaxConsecutivePages());
        return createResponse(HttpStatus.TOO_MANY_REQUESTS, ex.getErrorCode(),
                "Maximum consecutive pagination requests reached", ex.getDetails());
    }

    @ExceptionHandler(GuardRejectedException.class)
    public ResponseEntity<ProblemDetail> handleGuardRejected(GuardRejectedException ex) {
        log.warn("Query rejected by security guard: code={}, violations={}", ex.getErrorCode(), ex.getViolations());
        return createResponse(HttpStatus.UNPROCESSABLE_ENTITY, ex.getErrorCode(),
                "The generated query violated security policies", ex.getDetails());
    }

    @ExceptionHandler(InvalidSqlException.class)
    public ResponseEntity<ProblemDetail> handleInvalidSql(InvalidSqlException ex) {
        log.warn("Invalid SQL generated: code={}, message={}", ex.getErrorCode(), ex.getMessage());
        return createResponse(HttpStatus.UNPROCESSABLE_ENTITY, ex.getErrorCode(),
                "The generated SQL could not be executed", ex.getDetails());
    }

    @ExceptionHandler(ResultTooLargeException.class)
    public ResponseEntity<ProblemDetail> handleResultTooLarge(ResultTooLargeException ex) {
        log.warn("Query result exceeded byte limit: bytes={}, maxBytes={}", ex.getBytes(), ex.getMaxBytes());
        // The REST contract has always reported byte overflow as TOO_MANY_ROWS. MCP keeps
        // the precise RESULT_TOO_LARGE code in its own error mapper.
        return createResponse(HttpStatus.UNPROCESSABLE_ENTITY, "TOO_MANY_ROWS",
                "The query produced more rows than permitted", ex.getDetails());
    }

    @ExceptionHandler(TooManyRowsException.class)
    public ResponseEntity<ProblemDetail> handleTooManyRows(TooManyRowsException ex) {
        log.warn("Query produced too many rows: limit={}", ex.getLimit());
        return createResponse(HttpStatus.UNPROCESSABLE_ENTITY, ex.getErrorCode(),
                "The query produced more rows than permitted", ex.getDetails());
    }

    @ExceptionHandler(TooManyConcurrentQueriesException.class)
    public ResponseEntity<ProblemDetail> handleConcurrencyLimit(TooManyConcurrentQueriesException ex) {
        log.warn("Concurrency limit reached: maxConcurrent={}", ex.getMaxConcurrent());
        return createResponse(HttpStatus.TOO_MANY_REQUESTS, ex.getErrorCode(),
                "The system is currently handling the maximum number of concurrent queries", ex.getDetails());
    }

    @ExceptionHandler(ExecutionTimeoutException.class)
    public ResponseEntity<ProblemDetail> handleTimeout(ExecutionTimeoutException ex) {
        log.warn("Query execution timed out: {}", ex.getMessage());
        return createResponse(HttpStatus.GATEWAY_TIMEOUT, ex.getErrorCode(), "The query execution timed out",
                ex.getDetails());
    }

    @ExceptionHandler(LlmUnavailableException.class)
    public ResponseEntity<ProblemDetail> handleLlmUnavailable(LlmUnavailableException ex) {
        log.error("AI language model unavailable: {}", ex.getMessage(), ex);
        return createResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getErrorCode(),
                "The AI language model service is currently unavailable", ex.getDetails());
    }

    @ExceptionHandler(SemanticLayerException.class)
    public ResponseEntity<ProblemDetail> handleSemanticError(SemanticLayerException ex) {
        log.error("Semantic layer error: {}", ex.getMessage(), ex);
        return createResponse(HttpStatus.INTERNAL_SERVER_ERROR, ex.getErrorCode(),
                "An error occurred in the semantic layer", ex.getDetails());
    }

    @ExceptionHandler(NabehException.class)
    public ResponseEntity<ProblemDetail> handleGenericNabehException(NabehException ex) {
        log.warn("Nabeh processing error: code={}, message={}", ex.getErrorCode(), ex.getMessage());
        return createResponse(HttpStatus.BAD_REQUEST, ex.getErrorCode(), "Query processing failed", ex.getDetails());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpectedException(Exception ex) {
        log.error("Unexpected error in Nabeh controller: {}", ex.getMessage(), ex);
        return createResponse(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred",
                Map.of());
    }

    private ResponseEntity<ProblemDetail> createResponse(HttpStatus status, String code, String safeMessage,
            Map<String, Object> details) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, safeMessage);
        pd.setTitle(code);
        pd.setProperty("code", code);
        pd.setProperty("message", safeMessage);
        if (details != null && !details.isEmpty()) {
            pd.setProperty("details", details);
        }
        String history = ChatHistorySignals.consume();
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (history != null) {
            builder.header(ChatHistorySignals.HEADER, history);
        }
        return builder.body(pd);
    }
}
