package io.github.nabehhq.nabeh.mcp;

/**
 * Optional per-tool authority gate. The default is allow-all, preserving the v0.1 MCP contract; hosts that enable
 * {@code nabeh.mcp.security.enabled} get the Spring Security implementation when Spring Security is on the classpath.
 */
public interface McpToolAuthorizer {

    /**
     * Requires the caller to hold {@code authority}.
     *
     * @throws io.github.nabehhq.nabeh.api.UnauthenticatedException
     *             when no authenticated caller is present
     * @throws io.github.nabehhq.nabeh.api.NabehException
     *             with code {@code FORBIDDEN} when the caller lacks the authority
     */
    void require(String authority);

    static McpToolAuthorizer allowAll() {
        return authority -> {
        };
    }
}
