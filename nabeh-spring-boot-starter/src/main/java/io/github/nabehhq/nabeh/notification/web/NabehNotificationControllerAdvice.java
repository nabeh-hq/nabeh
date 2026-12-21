package io.github.nabehhq.nabeh.notification.web;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;

/**
 * RFC 7807 {@link ProblemDetail} exception handler for {@link NabehNotificationController} (§7.3).
 */
@RestControllerAdvice(assignableTypes = NabehNotificationController.class)
public class NabehNotificationControllerAdvice {

    private static final Logger log = LoggerFactory.getLogger(NabehNotificationControllerAdvice.class);

    @ExceptionHandler(UnauthenticatedException.class)
    public ResponseEntity<ProblemDetail> handleUnauthenticated(UnauthenticatedException ex) {
        return createResponse(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleIllegalArgument(IllegalArgumentException ex) {
        return createResponse(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request is invalid");
    }

    @ExceptionHandler(NabehException.class)
    public ResponseEntity<ProblemDetail> handleNabehException(NabehException ex) {
        log.warn("Notification error: code={}, message={}", ex.getErrorCode(), ex.getMessage());
        String code = ex.getErrorCode();
        HttpStatus status = statusFor(code);
        return createResponse(status, code, safeMessage(code, ex.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        log.error("Unexpected error in notification controller", ex);
        return createResponse(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred");
    }

    private static HttpStatus statusFor(String code) {
        return switch (code) {
            case "UNAUTHENTICATED" -> HttpStatus.UNAUTHORIZED;
            case "NOTIFICATION_REQUIRES_AUTH", "CUSTOM_RECIPIENT_NOT_ALLOWED" -> HttpStatus.FORBIDDEN;
            case "NOTIFICATION_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            case "INVALID_NOTIFICATION_EMAIL", "INVALID_NOTIFICATION_EVENT", "INVALID_REQUEST" ->
                    HttpStatus.BAD_REQUEST;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    private static String safeMessage(String code, @Nullable String detail) {
        if (("INVALID_NOTIFICATION_EMAIL".equals(code) || "INVALID_NOTIFICATION_EVENT".equals(code)) && detail != null
                && !detail.isBlank()) {
            return detail;
        }
        return switch (code) {
            case "UNAUTHENTICATED" -> "Authentication is required";
            case "NOTIFICATION_REQUIRES_AUTH" -> "Notifications require an authenticated caller";
            case "CUSTOM_RECIPIENT_NOT_ALLOWED" -> "Custom notification email recipients are disabled";
            case "NOTIFICATION_NOT_FOUND" -> "Notification not found";
            case "INVALID_NOTIFICATION_EMAIL" -> "Notification email address is invalid";
            case "INVALID_NOTIFICATION_EVENT" -> "Invalid notification event";
            default -> "Notification request failed";
        };
    }

    private static ResponseEntity<ProblemDetail> createResponse(HttpStatus status, String code, String safeMessage) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, safeMessage);
        problem.setTitle(code);
        problem.setProperty("code", code);
        problem.setProperty("message", safeMessage);
        return ResponseEntity.status(status).body(problem);
    }
}
