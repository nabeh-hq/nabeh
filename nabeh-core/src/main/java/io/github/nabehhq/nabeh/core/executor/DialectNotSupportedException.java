package io.github.nabehhq.nabeh.core.executor;

import io.github.nabehhq.nabeh.api.NabehException;

/**
 * Thrown when the probed database dialect is not supported for report streaming (e.g. H2). Report startup fails with an
 * actionable message.
 */
public class DialectNotSupportedException extends NabehException {

    public DialectNotSupportedException(String message) {
        super("DIALECT_NOT_SUPPORTED", message);
    }
}
