package io.github.nabehhq.nabeh.mcp;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.QueryCancellation;
import io.github.nabehhq.nabeh.core.executor.JdbcQueryCancellation;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Connects a STREAMABLE MCP request's servlet lifecycle to a query cancellation token. A disconnect fires
 * {@code onError}/{@code onTimeout} (and eventually {@code onComplete}), so the executor can call
 * {@link java.sql.Statement#cancel()} instead of waiting for the statement timeout.
 */
final class McpRequestCancellation {

    private McpRequestCancellation() {
    }

    static QueryCancellation forRequest(@Nullable HttpServletRequest request) {
        if (request == null) {
            return QueryCancellation.noop();
        }
        JdbcQueryCancellation cancellation = new JdbcQueryCancellation();
        if (!request.isAsyncStarted()) {
            // The MCP streamable transport normally starts async before invoking a tool.
            // Without an AsyncContext there is nothing to observe, so keep the no-op token.
            return QueryCancellation.noop();
        }
        try {
            request.getAsyncContext().addListener(new AsyncListener() {
                @Override
                public void onComplete(AsyncEvent event) {
                    cancellation.cancel();
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    cancellation.cancel();
                }

                @Override
                public void onError(AsyncEvent event) {
                    cancellation.cancel();
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                    event.getAsyncContext().addListener(this);
                }
            });
        } catch (IllegalStateException ex) {
            return QueryCancellation.noop();
        }
        return cancellation;
    }
}
