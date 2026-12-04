package io.github.nabehhq.nabeh.core.guard;

/**
 * How the guard treats an explicit {@code LIMIT}/{@code FETCH} above the configured cap.
 */
public enum LimitPolicy {
    /**
     * Silently clamp the explicit limit down to the cap. The historical behavior used by generated SQL and saved-query
     * replay.
     */
    CLAMP,

    /**
     * Reject an explicit limit above the cap with {@code LIMIT_EXCEEDS_CAP}. Used for caller-authored SQL where
     * silently rewriting the request would misrepresent the result.
     */
    REJECT
}
