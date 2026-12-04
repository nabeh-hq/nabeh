package io.github.nabehhq.nabeh.pipeline;

import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.QueryResult;
import io.github.nabehhq.nabeh.api.Stage;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;

/**
 * Outcome of Stage 0a conversational continuation classification and execution.
 */
public sealed interface ContinuationOutcome {

    NotAContinuation NOT_CONTINUATION = new NotAContinuation();

    record NotAContinuation() implements ContinuationOutcome {
    }

    record PageServed(QueryResult result, PaginationCursorRecord updatedRecord, StoredCursorSnapshot snapshot,
            String action, String outcomeTag, String sql, @Nullable String explanation, String language, int rowCount,
            Map<Stage, Long> stageTimings) implements ContinuationOutcome {
    }

    record BoundaryNotice(QueryResult result, String action, String outcomeTag, String language,
            boolean createHistoryChat, @Nullable StoredCursorSnapshot snapshot) implements ContinuationOutcome {
    }
}
