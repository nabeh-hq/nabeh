package io.github.nabehhq.nabeh.api;

import java.util.function.Consumer;

/**
 * Public service interface for executing natural-language questions against the database.
 */
public interface NabehService {

    /**
     * Executes the question synchronously through the pipeline for trusted host callers.
     *
     * @param request
     *            the user question and context
     *
     * @return the query result including SQL, explanation, answer, and rows
     */
    default QueryResult ask(AskRequest request) {
        return ask(request, CallerScope.HOST, event -> {
        }, QueryCancellation.noop());
    }

    /**
     * Executes the question synchronously with default context for trusted host callers.
     *
     * @param question
     *            the natural language question
     *
     * @return the query result
     */
    default QueryResult ask(String question) {
        return ask(new AskRequest(question));
    }

    /**
     * Executes the question synchronously while streaming progress events for trusted host callers.
     *
     * @param request
     *            the user question and context
     * @param eventConsumer
     *            callback invoked as each stage starts, makes progress, or completes
     *
     * @return the final query result
     */
    default QueryResult ask(AskRequest request, Consumer<StageEvent> eventConsumer) {
        return ask(request, CallerScope.HOST, eventConsumer, QueryCancellation.noop());
    }

    /**
     * Executes the question synchronously while streaming progress events for trusted host callers.
     *
     * @param question
     *            the natural language question
     * @param eventConsumer
     *            callback invoked as each stage starts, makes progress, or completes
     *
     * @return the final query result
     */
    default QueryResult ask(String question, Consumer<StageEvent> eventConsumer) {
        return ask(new AskRequest(question), eventConsumer);
    }

    /**
     * Executes the question with an explicit caller identity scope.
     *
     * @param request
     *            the user question and context
     * @param scope
     *            caller identity scope
     *
     * @return the final query result
     */
    default QueryResult ask(AskRequest request, CallerScope scope) {
        return ask(request, scope, event -> {
        }, QueryCancellation.noop());
    }

    /**
     * Executes the question with an explicit caller identity scope and progress listener.
     *
     * @param request
     *            the user question and context
     * @param scope
     *            caller identity scope
     * @param eventConsumer
     *            callback invoked as each stage starts, makes progress, or completes
     *
     * @return the final query result
     */
    default QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer) {
        return ask(request, scope, eventConsumer, QueryCancellation.noop());
    }

    /**
     * Master pipeline execution method with caller scope, progress listener, and cancellation hook.
     *
     * @param request
     *            the user question and context
     * @param scope
     *            caller identity scope
     * @param eventConsumer
     *            callback invoked as each stage starts, makes progress, or completes
     * @param cancellation
     *            cooperative cancellation token
     *
     * @return the final query result
     */
    QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation);

    /**
     * Same as {@link #ask(AskRequest, CallerScope, Consumer, QueryCancellation)} with the entry point recorded on the
     * ask audit. The default ignores {@code origin} so an implementation that only overrides the four-argument method
     * keeps working. {@code DefaultNabehService} records {@code origin}.
     */
    default QueryResult ask(AskRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation, AskOrigin origin) {
        return ask(request, scope, eventConsumer, cancellation);
    }

    /**
     * Executes a deterministic cursor pagination request for trusted host callers.
     */
    default QueryResult fetchPage(PageRequest request) {
        return fetchPage(request, CallerScope.HOST, event -> {
        }, QueryCancellation.noop(), AskOrigin.INTERNAL);
    }

    /**
     * Executes a deterministic cursor pagination request with an explicit caller identity scope.
     */
    default QueryResult fetchPage(PageRequest request, CallerScope scope) {
        return fetchPage(request, scope, event -> {
        }, QueryCancellation.noop(), AskOrigin.INTERNAL);
    }

    /**
     * Executes a deterministic cursor pagination request with caller scope, progress listener, and cancellation hook.
     */
    default QueryResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation) {
        return fetchPage(request, scope, eventConsumer, cancellation, AskOrigin.INTERNAL);
    }

    /**
     * Master cursor pagination execution method.
     */
    default QueryResult fetchPage(PageRequest request, CallerScope scope, Consumer<StageEvent> eventConsumer,
            QueryCancellation cancellation, AskOrigin origin) {
        throw new UnsupportedOperationException(
                "Cursor pagination is not supported by this NabehService implementation");
    }
}
