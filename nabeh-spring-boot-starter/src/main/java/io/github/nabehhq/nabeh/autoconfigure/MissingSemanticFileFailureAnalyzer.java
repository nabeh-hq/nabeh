package io.github.nabehhq.nabeh.autoconfigure;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

import io.github.nabehhq.nabeh.api.SemanticLayerException;

/**
 * Diagnostics and prescribed remediation when the semantic layer YAML file cannot be found.
 */
public class MissingSemanticFileFailureAnalyzer extends AbstractFailureAnalyzer<SemanticLayerException> {

    @Override
    protected @Nullable FailureAnalysis analyze(Throwable rootFailure, SemanticLayerException cause) {
        String message = cause.getMessage() != null ? cause.getMessage() : "";
        if (!message.contains("does not exist") && !message.contains("cannot be found")) {
            return null;
        }

        String description = "Nabeh was unable to locate the required semantic layer file: " + message;
        String action = "Verify that 'nabeh.semantic.files' points to a valid file on your classpath "
                + "(e.g. classpath:nabeh/semantic.yaml) or filesystem (e.g. file:/etc/nabeh/semantic.yaml), "
                + "and that the file contains valid semantic layer definitions.";

        return new FailureAnalysis(description, action, cause);
    }
}
