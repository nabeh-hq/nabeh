package io.github.nabehhq.nabeh.server.config;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Authentication settings for the runnable Nabeh server.
 * <p>
 * Nested under the existing {@code nabeh.security.*} namespace owned by the starter
 * ({@code nabeh.security.allow-anonymous}) so operators see one security block, not two.
 */
@ConfigurationProperties(prefix = "nabeh.security.auth")
public class NabehAuthProperties {

    /** Local form-login user store (dev / self-hosted deployments without an IdP). */
    private final Local local = new Local();

    /** OIDC / OAuth2 IdP integration (Keycloak, Entra, Okta, ...). */
    private final Oidc oidc = new Oidc();

    public Local getLocal() {
        return local;
    }

    public Oidc getOidc() {
        return oidc;
    }

    public static class Local {

        /** In-memory users for non-OIDC deployments. Passwords use the {@code {bcrypt}} format. */
        private List<LocalUser> users = new ArrayList<>();

        public List<LocalUser> getUsers() {
            return users;
        }

        public void setUsers(List<LocalUser> users) {
            this.users = users;
        }
    }

    public static class LocalUser {

        private String username;

        private @Nullable String email;

        /** {@code DelegatingPasswordEncoder} format, e.g. {@code {bcrypt}$2a$12$...}. */
        private String password;

        private List<String> roles = List.of("NABEH_USER");

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public @Nullable String getEmail() {
            return email;
        }

        public void setEmail(@Nullable String email) {
            this.email = email;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public List<String> getRoles() {
            return roles;
        }

        public void setRoles(List<String> roles) {
            this.roles = roles;
        }
    }

    public static class Oidc {

        private boolean enabled = false;

        /** Principal attribute used as the Nabeh actor id / display name. */
        private String usernameAttribute = "preferred_username";

        /** Dot-separated claim path holding the roles to map to Spring authorities. */
        private String rolesAttribute = "realm_access.roles";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getUsernameAttribute() {
            return usernameAttribute;
        }

        public void setUsernameAttribute(String usernameAttribute) {
            this.usernameAttribute = usernameAttribute;
        }

        public String getRolesAttribute() {
            return rolesAttribute;
        }

        public void setRolesAttribute(String rolesAttribute) {
            this.rolesAttribute = rolesAttribute;
        }
    }
}
