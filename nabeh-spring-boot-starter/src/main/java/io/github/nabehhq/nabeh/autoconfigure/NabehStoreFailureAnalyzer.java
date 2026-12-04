package io.github.nabehhq.nabeh.autoconfigure;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;

/**
 * Explains persistent store configuration failures.
 */
public class NabehStoreFailureAnalyzer extends AbstractFailureAnalyzer<NabehStoreConfigurationException> {

    @Override
    protected @Nullable FailureAnalysis analyze(Throwable rootFailure, NabehStoreConfigurationException cause) {
        return new FailureAnalysis(cause.getMessage(),
                "Configure a writable persistence target and add the provider artifact for the selected store. "
                        + "See docs/configuration.md (conversation memory and schema index stores).",
                cause);
    }
}
