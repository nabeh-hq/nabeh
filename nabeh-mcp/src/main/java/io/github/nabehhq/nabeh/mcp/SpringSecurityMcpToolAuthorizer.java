package io.github.nabehhq.nabeh.mcp;

import java.util.Map;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;

/**
 * Spring Security-backed authorizer, registered only when Spring Security is present.
 */
public class SpringSecurityMcpToolAuthorizer implements McpToolAuthorizer {

    private static final String ROLE_PREFIX = "ROLE_";

    private final NabehMcpProperties properties;

    public SpringSecurityMcpToolAuthorizer(NabehMcpProperties properties) {
        this.properties = properties;
    }

    @Override
    public void require(String authority) {
        if (!properties.getSecurity().isEnabled()) {
            return;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            throw new UnauthenticatedException("Authentication required for MCP tool");
        }
        // Accept both an exact authority and Spring's ROLE_-prefixed form. OIDC role
        // mappers (including nabeh-server's) emit ROLE_* authorities, so requiring the
        // bare string would make per-tool RBAC unusable with role claims.
        String roleForm = authority.startsWith(ROLE_PREFIX) ? null : ROLE_PREFIX + authority;
        for (GrantedAuthority granted : authentication.getAuthorities()) {
            String grantedAuthority = granted.getAuthority();
            if (authority.equals(grantedAuthority) || (roleForm != null && roleForm.equals(grantedAuthority))) {
                return;
            }
        }
        throw new NabehException("FORBIDDEN", "Caller is missing the required MCP tool authority",
                Map.of("requiredAuthority", authority));
    }
}
