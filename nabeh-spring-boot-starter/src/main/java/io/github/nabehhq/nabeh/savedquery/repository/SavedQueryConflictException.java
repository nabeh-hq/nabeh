package io.github.nabehhq.nabeh.savedquery.repository;

/**
 * Thrown when a saved-query insert or an SQL-edit update loses a race on the
 * {@code UNIQUE (tenant_id, actor_id, sql_hash)} index. The service catches this and re-reads the winning row: save
 * returns it with {@code 200} (dedupe hit), an edit maps it to {@code 409 DUPLICATE_SAVED_QUERY}.
 * <p>
 * Unchecked because repository signatures do not advertise it; it is an expected concurrency outcome rather than a
 * caller programming error.
 */
public class SavedQueryConflictException extends RuntimeException {

    public SavedQueryConflictException(String message) {
        super(message);
    }

    public SavedQueryConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
