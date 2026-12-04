package io.github.nabehhq.nabeh.api;

import java.util.Objects;

import org.jspecify.annotations.NullMarked;

/**
 * Utility methods for building partition-isolated keys bound to a {@link CallerScope}.
 */
@NullMarked
public final class CallerKeys {

    private CallerKeys() {
    }

    /**
     * Constructs a scoped conversation key to isolate conversation turns between callers. Sanitizes delimiters to
     * prevent partition delimiter confusion.
     *
     * @param scope
     *            the caller's server-side identity
     * @param conversationId
     *            the client-supplied conversation identifier
     *
     * @return fully-qualified, partition-isolated conversation key
     */
    public static String conversation(CallerScope scope, String conversationId) {
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(conversationId, "conversationId must not be null");

        String sanitizedConvId = conversationId.trim().replace(':', '_');
        return scope.partitionKey() + ":" + sanitizedConvId;
    }
}
