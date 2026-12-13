package io.github.nabehhq.nabeh.savedquery;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.nabehhq.nabeh.api.GuardRejectedException;
import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;

/**
 * Exception handler for saved-query endpoints. Returns RFC 7807 {@link ProblemDetail} responses without leaking raw SQL
 * or stack traces.
 * <p>
 * Guard rejections are {@code 422 INVALID_SQL} with the violation list so the Edit SQL dialog can render them inline
 * (§9.4) — except {@code COLUMN_DENIED}/{@code STAR_SELECT_DENIED}, where the response carries only the code and a
 * generic message: any tenant user may run a favorite, so the error body must never publish the denied column token
 * (§6/§10).
 */
@RestControllerAdvice(assignableTypes = { NabehSavedQueryController.class, NabehScheduleController.class })
public class NabehSavedQueryControllerAdvice {

    private static final Logger log = LoggerFactory.getLogger(NabehSavedQueryControllerAdvice.class);

    private static final String DENIED_COLUMN_MESSAGE = "A column denied by policy is referenced";
    private static final String DENIED_STAR_MESSAGE = "Selecting all columns is denied by policy";

    @ExceptionHandler(UnauthenticatedException.class)
    public ResponseEntity<ProblemDetail> handleUnauthenticated(UnauthenticatedException ex) {
        return createResponse(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required", false);
    }

    @ExceptionHandler(GuardRejectedException.class)
    public ResponseEntity<ProblemDetail> handleGuardRejected(GuardRejectedException ex) {
        log.warn("Saved query rejected by security guard: violations={}", ex.getViolations());
        ProblemDetail problem = problem(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_SQL",
                "The SQL failed security validation");
        problem.setProperty("violations", sanitiseForResponse(ex.getViolations()));
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(problem);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleIllegalArgument(IllegalArgumentException ex) {
        return createResponse(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "The pagination cursor is invalid", false);
    }

    @ExceptionHandler(NabehException.class)
    public ResponseEntity<ProblemDetail> handleNabehException(NabehException ex) {
        log.warn("Saved query processing error: code={}, message={}", ex.getErrorCode(), ex.getMessage());
        String code = ex.getErrorCode();
        HttpStatus status = statusFor(code);
        boolean retryAfter = status == HttpStatus.SERVICE_UNAVAILABLE;
        String detail = specificDetail(code, ex.getMessage());
        return createResponse(status, code, detail, retryAfter);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        log.error("Unexpected error in saved-query controller", ex);
        return createResponse(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred",
                false);
    }

    /** Denied-column violations degrade to code + generic message, never the token. */
    private static List<SqlViolation> sanitiseForResponse(List<SqlViolation> violations) {
        return violations.stream().map(violation -> switch (violation.code()) {
            case "COLUMN_DENIED" -> new SqlViolation(violation.code(), DENIED_COLUMN_MESSAGE, null);
            case "STAR_SELECT_DENIED" -> new SqlViolation(violation.code(), DENIED_STAR_MESSAGE, null);
            default -> violation;
        }).toList();
    }

    private static HttpStatus statusFor(String code) {
        return switch (code) {
            case "UNAUTHENTICATED" -> HttpStatus.UNAUTHORIZED;
            case "SAVED_QUERY_FORBIDDEN", "SAVED_QUERIES_REQUIRE_AUTH", "REPORTS_REQUIRE_AUTH",
                    "SCHEDULE_REQUIRES_AUTH", "CUSTOM_RECIPIENT_NOT_ALLOWED" -> HttpStatus.FORBIDDEN;
            case "SAVED_QUERY_NOT_FOUND", "SCHEDULE_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            case "DUPLICATE_SAVED_QUERY", "SCHEDULE_DUPLICATE", "SCHEDULE_NAME_TAKEN", "SCHEDULE_LIMIT" ->
                    HttpStatus.CONFLICT;
            case "INVALID_NAME", "INVALID_REQUEST", "INVALID_QUESTION", "INVALID_CURSOR", "UNSUPPORTED_FORMAT",
                    "SQL_TOO_LARGE", "QUESTION_REJECTED", "MUTATIVE_INTENT", "INVALID_SCHEDULE", "INVALID_TIMEZONE",
                    "RESERVED_IDEMPOTENCY_KEY", "INVALID_NOTIFICATION_EMAIL", "INVALID_NOTIFICATION_EVENT" ->
                    HttpStatus.BAD_REQUEST;
            case "TOO_MANY_ACTIVE_REPORTS", "QUEUE_FULL" -> HttpStatus.TOO_MANY_REQUESTS;
            case "QUEUE_UNAVAILABLE" -> HttpStatus.SERVICE_UNAVAILABLE;
            case "STORAGE_ERROR", "INTERNAL", "INTERNAL_ERROR" -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    private static String safeMessage(String code) {
        return switch (code) {
            case "UNAUTHENTICATED" -> "Authentication is required";
            case "SAVED_QUERY_NOT_FOUND" -> "Saved query not found";
            case "SCHEDULE_NOT_FOUND" -> "Schedule not found";
            case "SCHEDULE_DUPLICATE" -> "An identical schedule already exists";
            case "SCHEDULE_NAME_TAKEN" -> "A schedule with this name already exists";
            case "SCHEDULE_LIMIT" -> "This saved query already has the maximum number of schedules";
            case "SAVED_QUERY_FORBIDDEN" -> "Only the creator can change this saved query";
            case "SAVED_QUERIES_REQUIRE_AUTH" -> "Saving a query requires an authenticated caller";
            case "SCHEDULE_REQUIRES_AUTH" -> "Scheduling a query requires an authenticated caller";
            case "REPORTS_REQUIRE_AUTH" -> "Anonymous report generation is disabled";
            case "INVALID_NAME" -> "The saved query name is invalid";
            case "INVALID_REQUEST" -> "The request is invalid";
            case "INVALID_QUESTION" -> "The question is invalid";
            case "INVALID_CURSOR" -> "The pagination cursor is invalid";
            case "UNSUPPORTED_FORMAT" -> "The requested format is not supported";
            case "SQL_TOO_LARGE" -> "The SQL exceeds the maximum stored size";
            case "DUPLICATE_SAVED_QUERY" -> "Another saved query already uses this SQL";
            case "TOO_MANY_ACTIVE_REPORTS" -> "Maximum active reports per actor reached";
            case "QUEUE_FULL" -> "The report queue is full";
            case "QUEUE_UNAVAILABLE" -> "Report execution is temporarily unavailable";
            case "ROW_LIMIT_EXCEEDED" -> "The report exceeded the configured row cap";
            case "SQL_SCHEMA_MISMATCH" -> "The query no longer matches the database schema";
            case "QUERY_REJECTED" -> "The query was rejected by security validation";
            case "QUERY_FAILED" -> "The query could not be completed";
            case "INVALID_SCHEDULE" -> "The schedule is invalid";
            case "INVALID_TIMEZONE" -> "The timezone is invalid";
            case "RESERVED_IDEMPOTENCY_KEY" -> "That Idempotency-Key prefix is reserved";
            case "INVALID_NOTIFICATION_EMAIL" -> "Notification email address is invalid";
            case "INVALID_NOTIFICATION_EVENT" -> "Invalid notification event";
            case "CUSTOM_RECIPIENT_NOT_ALLOWED" -> "Custom notification email recipients are disabled";
            default -> "Saved query processing failed";
        };
    }

    /** Dialogs show the compiler's sentence under the field for these codes. */
    private static String specificDetail(String code, @Nullable String message) {
        if (("INVALID_SCHEDULE".equals(code) || "INVALID_TIMEZONE".equals(code)
                || "INVALID_NOTIFICATION_EMAIL".equals(code) || "INVALID_NOTIFICATION_EVENT".equals(code))
                && message != null && !message.isBlank()) {
            return message;
        }
        return safeMessage(code);
    }

    private static ResponseEntity<ProblemDetail> createResponse(HttpStatus status, String code, String safeMessage,
            boolean retryAfter) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (retryAfter) {
            builder.header(HttpHeaders.RETRY_AFTER, "5");
        }
        return builder.body(problem(status, code, safeMessage));
    }

    private static ProblemDetail problem(HttpStatus status, String code, String safeMessage) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, safeMessage);
        problem.setTitle(code);
        problem.setProperty("code", code);
        problem.setProperty("message", safeMessage);
        return problem;
    }
}
