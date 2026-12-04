package io.github.nabehhq.nabeh.pipeline;

import io.github.nabehhq.nabeh.api.CallerScope;

/**
 * Removes a generated statement from the query cache after negative feedback.
 */
public interface CachedSqlEviction {

    /**
     * Drop the cached SQL for this question and any same-partition copy of the statement.
     *
     * @param scope
     *            the caller whose cache partition owns the entry
     * @param question
     *            the question that produced the SQL
     * @param sql
     *            the statement to remove
     */
    void evictCachedSql(CallerScope scope, String question, String sql);
}
