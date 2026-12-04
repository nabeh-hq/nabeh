package io.github.nabehhq.nabeh.server.security;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.stereotype.Component;

import io.github.nabehhq.nabeh.server.config.NabehAuthProperties;

/**
 * Maps roles from the OIDC id-token claims to Spring {@code ROLE_*} authorities.
 * <p>
 * Keycloak puts realm roles at {@code realm_access.roles}; Entra/Okta deployments can point
 * {@code nabeh.security.auth.oidc.roles-attribute} at their own claim path (dot-separated). Without this mapper the
 * {@code hasAnyRole("NABEH_USER", "NABEH_ADMIN")} rules would reject every OIDC login, because Spring only contributes
 * {@code OIDC_USER} by default.
 */
@Component
@ConditionalOnProperty(name = "nabeh.security.auth.oidc.enabled", havingValue = "true")
public class NabehOidcRoleGranter implements GrantedAuthoritiesMapper {

    private static final String ROLE_PREFIX = "ROLE_";

    private final String rolesAttribute;

    public NabehOidcRoleGranter(NabehAuthProperties props) {
        this.rolesAttribute = props.getOidc().getRolesAttribute();
    }

    @Override
    public Collection<? extends GrantedAuthority> mapAuthorities(Collection<? extends GrantedAuthority> authorities) {
        Set<GrantedAuthority> mapped = new LinkedHashSet<>();

        for (GrantedAuthority authority : authorities) {
            // Keep what Spring already mapped (e.g. OIDC_USER)
            mapped.add(authority);

            if (authority instanceof OidcUserAuthority oidcAuthority) {
                Map<String, Object> claims = oidcAuthority.getIdToken().getClaims();
                for (String role : extractRoles(claims, rolesAttribute)) {
                    String upper = role.toUpperCase(Locale.ROOT);
                    mapped.add(new SimpleGrantedAuthority(upper.startsWith(ROLE_PREFIX) ? upper : ROLE_PREFIX + upper));
                }
            }
        }

        return mapped;
    }

    /**
     * Navigates a dot-separated claim path (e.g. {@code realm_access.roles}) and returns the string entries of the
     * collection found there.
     */
    private static Collection<String> extractRoles(Map<String, Object> claims, String path) {
        Object current = claims;

        for (String segment : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else {
                return List.of();
            }
        }

        if (current instanceof Collection<?> collection) {
            return collection.stream().filter(String.class::isInstance).map(String.class::cast).toList();
        }

        return List.of();
    }
}
