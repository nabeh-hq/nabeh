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
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.i18n.CallerLocaleResolver;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves the authenticated caller's preferred locale in {@code nabeh-server} from {@link OidcUser#getLocale()}.
 * <p>
 * Mirrors {@link ServerCallerEmailResolver}'s authentication guard parity and strictly validates candidate tags against
 * {@link LocaleRegistry#normalizeEnabledTag(String)}.
 */
@Component
public class ServerCallerLocaleResolver implements CallerLocaleResolver {

    private final LocaleRegistry localeRegistry;

    public ServerCallerLocaleResolver(LocaleRegistry localeRegistry) {
        this.localeRegistry = Objects.requireNonNull(localeRegistry, "localeRegistry must not be null");
    }

    @Override
    public Optional<String> resolveLocale(@Nullable HttpServletRequest request, CallerScope caller) {
        Authentication auth = SecurityContextHolder.getContext() == null ? null
                : SecurityContextHolder.getContext().getAuthentication();
        if (auth == null && request != null && request.getUserPrincipal() instanceof Authentication reqAuth) {
            auth = reqAuth;
        }
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        if (auth.getPrincipal() instanceof OidcUser oidcUser) {
            String rawLocale = oidcUser.getLocale();
            String validated = localeRegistry.normalizeEnabledTag(rawLocale);
            return Optional.ofNullable(validated);
        }
        return Optional.empty();
    }
}
