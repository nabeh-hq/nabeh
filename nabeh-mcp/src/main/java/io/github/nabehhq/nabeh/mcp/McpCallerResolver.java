package io.github.nabehhq.nabeh.mcp;

import java.util.Objects;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import io.github.nabehhq.nabeh.web.NabehCallerResolver;
import io.modelcontextprotocol.common.McpTransportContext;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves who is calling an MCP tool. A missing HTTP request is {@link CallerScope#HOST} only when the server is
 * STDIO.
 */
public final class McpCallerResolver {

    private final NabehCallerResolver callerResolver;
    private final boolean stdio;

    public McpCallerResolver(NabehCallerResolver callerResolver, boolean stdio) {
        this.callerResolver = Objects.requireNonNull(callerResolver, "callerResolver must not be null");
        this.stdio = stdio;
    }

    public CallerScope resolve(@Nullable McpSyncRequestContext requestContext) {
        HttpServletRequest request = httpRequest(requestContext);
        if (request != null) {
            return callerResolver.resolveCaller(request);
        }
        if (stdio) {
            return CallerScope.HOST;
        }
        throw new UnauthenticatedException("Authentication required for MCP HTTP calls");
    }

    @Nullable
    HttpServletRequest httpRequest(@Nullable McpSyncRequestContext requestContext) {
        if (requestContext != null) {
            McpTransportContext transportContext = requestContext.transportContext();
            if (transportContext != null) {
                Object value = transportContext.get(NabehMcpHttp.REQUEST_KEY);
                if (value instanceof HttpServletRequest request) {
                    return request;
                }
            }
        }
        return NabehMcpHttp.currentRequest();
    }
}
