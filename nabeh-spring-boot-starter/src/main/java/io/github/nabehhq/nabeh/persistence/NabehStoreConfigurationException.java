package io.github.nabehhq.nabeh.persistence;

/**
 * Raised when a configured Nabeh store cannot be resolved or conflicts with host beans.
 */
public class NabehStoreConfigurationException extends RuntimeException {

    public NabehStoreConfigurationException(String message) {
        super(message);
    }

    public NabehStoreConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
