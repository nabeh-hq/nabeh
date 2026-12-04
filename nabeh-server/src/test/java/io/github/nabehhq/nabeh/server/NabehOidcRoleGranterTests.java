package io.github.nabehhq.nabeh.server;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;

import io.github.nabehhq.nabeh.server.config.NabehAuthProperties;
import io.github.nabehhq.nabeh.server.security.NabehOidcRoleGranter;
import io.github.nabehhq.nabeh.server.security.NabehSecurityConfig;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;

/**
 * Verifies claim-to-authority mapping: the {@code hasAnyRole("NABEH_USER", "NABEH_ADMIN")} rules in
 * {@link NabehSecurityConfig} only pass for OIDC users when this mapper prefixes the roles from the configured
 * (possibly nested) claim path.
 */
class NabehOidcRoleGranterTests {

    private NabehOidcRoleGranter granterWithRolesAttribute(String rolesAttribute) {
        NabehAuthProperties props = new NabehAuthProperties();
        props.getOidc().setRolesAttribute(rolesAttribute);
        return new NabehOidcRoleGranter(props);
    }

    private static OidcUserAuthority oidcAuthority(Map<String, Object> claims) {
        OidcIdToken idToken = new OidcIdToken("token-value", Instant.now(), Instant.now().plusSeconds(300), claims);
        return new OidcUserAuthority(idToken);
    }

    @Test
    void mapsNestedKeycloakRealmRolesWithPrefix() {
        var granter = granterWithRolesAttribute("realm_access.roles");
        OidcUserAuthority authority = oidcAuthority(Map.of(IdTokenClaimNames.SUB, "user-1", "realm_access",
                Map.of("roles", List.of("NABEH_USER", "nabeh_admin", "ROLE_REPORT_VIEWER"))));

        Collection<? extends GrantedAuthority> mapped = granter.mapAuthorities(List.of(authority));

        assertThat(mapped.stream().map(GrantedAuthority::getAuthority).toList(),
                containsInAnyOrder("OIDC_USER", "ROLE_NABEH_USER", "ROLE_NABEH_ADMIN", "ROLE_REPORT_VIEWER"));
    }

    @Test
    void mapsFlatClaimPath() {
        var granter = granterWithRolesAttribute("roles");
        OidcUserAuthority authority = oidcAuthority(Map.of("roles", List.of("NABEH_USER")));

        Collection<? extends GrantedAuthority> mapped = granter.mapAuthorities(List.of(authority));

        assertThat(mapped.stream().map(GrantedAuthority::getAuthority).toList(), hasItem("ROLE_NABEH_USER"));
    }

    @Test
    void missingClaimPathYieldsNoRoleAuthorities() {
        var granter = granterWithRolesAttribute("realm_access.roles");
        OidcUserAuthority authority = oidcAuthority(Map.of("sub", "user-1"));

        Collection<? extends GrantedAuthority> mapped = granter.mapAuthorities(List.of(authority));

        // Only Spring's own OIDC_USER survives; no ROLE_* is invented.
        assertThat(mapped.stream().map(GrantedAuthority::getAuthority).toList(), containsInAnyOrder("OIDC_USER"));
    }

    @Test
    void nonOidcAuthoritiesPassThroughUntouched() {
        var granter = granterWithRolesAttribute("realm_access.roles");

        Collection<? extends GrantedAuthority> mapped = granter
                .mapAuthorities(List.of(new SimpleGrantedAuthority("ROLE_NABEH_USER")));

        assertThat(mapped.stream().map(GrantedAuthority::getAuthority).toList(), containsInAnyOrder("ROLE_NABEH_USER"));
    }

    @Test
    void nonStringRoleEntriesAreIgnored() {
        var granter = granterWithRolesAttribute("realm_access.roles");
        OidcUserAuthority authority = oidcAuthority(Map.of("realm_access", Map.of("roles", List.of("NABEH_USER", 42))));

        Collection<? extends GrantedAuthority> mapped = granter.mapAuthorities(List.of(authority));

        assertThat(mapped.stream().map(GrantedAuthority::getAuthority).toList(), hasItem("ROLE_NABEH_USER"));
        assertThat(mapped.stream().map(GrantedAuthority::getAuthority).toList(), not(hasItem("ROLE_42")));
    }
}
