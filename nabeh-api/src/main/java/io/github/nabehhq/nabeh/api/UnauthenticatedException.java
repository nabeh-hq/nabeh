package io.github.nabehhq.nabeh.api;

/**
 * Thrown when an unauthenticated client attempts to access protected Nabeh APIs and anonymous access is disabled.
 */
public class UnauthenticatedException extends NabehException {

    public UnauthenticatedException(String message) {
        super("UNAUTHENTICATED", message);
    }

    public UnauthenticatedException(String message, Throwable cause) {
        super("UNAUTHENTICATED", message, cause);
    }
}
