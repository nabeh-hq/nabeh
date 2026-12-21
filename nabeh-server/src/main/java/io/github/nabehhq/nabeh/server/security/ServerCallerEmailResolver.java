package io.github.nabehhq.nabeh.server.security;

import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.notification.CallerEmailResolver;
import io.github.nabehhq.nabeh.server.config.NabehAuthProperties;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves the authenticated creator's email address in {@code nabeh-server} from {@link OidcUser} claims or the
 * matching configured {@link NabehAuthProperties.LocalUser} (D6).
 */
@Component
public class ServerCallerEmailResolver implements CallerEmailResolver {

    private final NabehAuthProperties authProperties;

    public ServerCallerEmailResolver(NabehAuthProperties authProperties) {
        this.authProperties = Objects.requireNonNull(authProperties, "authProperties must not be null");
    }

    @Override
    public Optional<String> resolveEmail(@Nullable HttpServletRequest request, CallerScope caller) {
        Authentication auth = SecurityContextHolder.getContext() == null ? null
                : SecurityContextHolder.getContext().getAuthentication();
        if (auth == null && request != null && request.getUserPrincipal() instanceof Authentication reqAuth) {
            auth = reqAuth;
        }
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        if (auth.getPrincipal() instanceof OidcUser oidcUser) {
            Boolean verified = oidcUser.getEmailVerified();
            if (verified != null && !verified) {
                return Optional.empty();
            }
            String email = oidcUser.getEmail();
            if (email != null && !email.isBlank()) {
                return Optional.of(email.trim());
            }
            return Optional.empty();
        }
        String username = auth.getName();
        if ((username == null || username.isBlank()) && caller != null) {
            username = caller.actorId();
        }
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        for (NabehAuthProperties.LocalUser user : authProperties.getLocal().getUsers()) {
            if (username.equals(user.getUsername())) {
                String email = user.getEmail();
                if (email != null && !email.isBlank()) {
                    return Optional.of(email.trim());
                }
                return Optional.empty();
            }
        }
        return Optional.empty();
    }
}
