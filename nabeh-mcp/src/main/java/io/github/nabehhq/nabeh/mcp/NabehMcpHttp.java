package io.github.nabehhq.nabeh.mcp;

import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.function.ServerRequest;

import io.modelcontextprotocol.common.McpTransportContext;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Carries the servlet request from the MCP WebMVC transport into the tool call.
 */
public final class NabehMcpHttp {

    public static final String REQUEST_KEY = "nabeh.mcp.httpRequest";

    private NabehMcpHttp() {
    }

    public static McpTransportContext extract(ServerRequest request) {
        HttpServletRequest http = currentRequest();
        if (http == null && request != null) {
            http = request.servletRequest();
        }
        if (http == null) {
            return McpTransportContext.EMPTY;
        }
        return McpTransportContext.create(Map.of(REQUEST_KEY, http));
    }

    static @Nullable HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest();
        }
        return null;
    }
}
