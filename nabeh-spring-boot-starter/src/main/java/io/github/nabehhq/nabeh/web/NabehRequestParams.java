package io.github.nabehhq.nabeh.web;

import java.time.Instant;
import java.time.format.DateTimeParseException;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.NabehException;

/**
 * Shared HTTP request parameter parsing helpers for Nabeh REST controllers.
 */
public final class NabehRequestParams {

    private NabehRequestParams() {
    }

    /**
     * Parses an optional ISO-8601 instant query parameter, throwing {@code INVALID_REQUEST} on malformed values.
     */
    public static @Nullable Instant parseInstant(String param, @Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new NabehException("INVALID_REQUEST", "Invalid timestamp for " + param + ": " + value);
        }
    }
}
