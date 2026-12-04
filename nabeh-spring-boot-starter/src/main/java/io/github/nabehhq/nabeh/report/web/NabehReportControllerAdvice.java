package io.github.nabehhq.nabeh.report.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.QuestionRejectedException;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;

/**
 * Exception handler for report endpoints. Returns RFC 7807 {@link ProblemDetail} responses without leaking raw SQL,
 * storage keys, or stack traces.
 */
@RestControllerAdvice(assignableTypes = NabehReportController.class)
public class NabehReportControllerAdvice {

    private static final Logger log = LoggerFactory.getLogger(NabehReportControllerAdvice.class);

    @ExceptionHandler(UnauthenticatedException.class)
    public ResponseEntity<ProblemDetail> handleUnauthenticated(UnauthenticatedException ex) {
        return createResponse(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required", false);
    }

    @ExceptionHandler(QuestionRejectedException.class)
    public ResponseEntity<ProblemDetail> handleQuestionRejected(QuestionRejectedException ex) {
        log.warn("Report question rejected: code={}", ex.getErrorCode());
        if (QuestionRejectedException.MUTATIVE_INTENT.equals(ex.getErrorCode())) {
            return createResponse(HttpStatus.BAD_REQUEST, "MUTATIVE_INTENT",
                    QuestionRejectedException.MUTATIVE_INTENT_MESSAGE, false);
        }
        return createResponse(HttpStatus.BAD_REQUEST, "INVALID_QUESTION", "The question is invalid", false);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleIllegalArgument(IllegalArgumentException ex) {
        return createResponse(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "The pagination cursor is invalid", false);
    }

    @ExceptionHandler(NabehException.class)
    public ResponseEntity<ProblemDetail> handleNabehException(NabehException ex) {
        log.warn("Report processing error: code={}, message={}", ex.getErrorCode(), ex.getMessage());
        String code = ex.getErrorCode();
        HttpStatus status = statusFor(code);
        boolean retryAfter = status == HttpStatus.SERVICE_UNAVAILABLE;
        return createResponse(status, code, safeMessage(code), retryAfter);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        log.error("Unexpected error in report controller", ex);
        return createResponse(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred",
                false);
    }

    private static HttpStatus statusFor(String code) {
        return switch (code) {
            case "UNAUTHENTICATED" -> HttpStatus.UNAUTHORIZED;
            case "REPORTS_REQUIRE_AUTH" -> HttpStatus.FORBIDDEN;
            case "INVALID_QUESTION", "INVALID_REQUEST", "UNSUPPORTED_FORMAT", "MUTATIVE_INTENT", "INVALID_CURSOR",
                    "QUESTION_REJECTED", "RESERVED_IDEMPOTENCY_KEY" -> HttpStatus.BAD_REQUEST;
            case "REPORT_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            case "REPORT_NOT_READY" -> HttpStatus.CONFLICT;
            case "CURSOR_EXPIRED" -> HttpStatus.GONE;
            case "TOO_MANY_ACTIVE_REPORTS", "QUEUE_FULL", "PAGINATION_BUDGET_EXCEEDED" -> HttpStatus.TOO_MANY_REQUESTS;
            case "QUEUE_UNAVAILABLE" -> HttpStatus.SERVICE_UNAVAILABLE;
            case "STORAGE_ERROR", "INTERNAL", "INTERNAL_ERROR" -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    private static String safeMessage(String code) {
        return switch (code) {
            case "REPORTS_REQUIRE_AUTH" -> "Anonymous report generation is disabled";
            case "INVALID_QUESTION" -> "The question is invalid";
            case "INVALID_REQUEST" -> "The request is invalid";
            case "UNSUPPORTED_FORMAT" -> "The requested format is not supported";
            case "MUTATIVE_INTENT" -> QuestionRejectedException.MUTATIVE_INTENT_MESSAGE;
            case "REPORT_NOT_FOUND" -> "Report not found";
            case "REPORT_NOT_READY" -> "Report is not ready";
            case "TOO_MANY_ACTIVE_REPORTS" -> "Maximum active reports per actor reached";
            case "QUEUE_FULL" -> "The report queue is full";
            case "QUEUE_UNAVAILABLE" -> "Report execution is temporarily unavailable";
            case "INVALID_CURSOR" -> "The pagination cursor is invalid";
            case "CURSOR_EXPIRED" -> "The pagination cursor has expired";
            case "PAGINATION_BUDGET_EXCEEDED" -> "Maximum pagination requests reached";
            case "ROW_LIMIT_EXCEEDED" -> "The report exceeded the configured row cap";
            case "BYTE_LIMIT_EXCEEDED" -> "The report exceeded the configured byte cap";
            case "TIMEOUT" -> "The report job timed out";
            case "STORAGE_ERROR" -> "A storage error occurred";
            case "QUERY_REJECTED" -> "The generated query was rejected";
            case "QUERY_FAILED" -> "The query could not be completed";
            case "SQL_SCHEMA_MISMATCH" -> "The query no longer matches the database schema";
            case "RESERVED_IDEMPOTENCY_KEY" -> "That Idempotency-Key prefix is reserved";
            default -> "Report processing failed";
        };
    }

    private static ResponseEntity<ProblemDetail> createResponse(HttpStatus status, String code, String safeMessage,
            boolean retryAfter) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, safeMessage);
        problem.setTitle(code);
        problem.setProperty("code", code);
        problem.setProperty("message", safeMessage);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (retryAfter) {
            builder.header(HttpHeaders.RETRY_AFTER, "5");
        }
        return builder.body(problem);
    }
}
