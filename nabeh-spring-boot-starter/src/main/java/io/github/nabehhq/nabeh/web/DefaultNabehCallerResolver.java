package io.github.nabehhq.nabeh.web;

import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.ClassUtils;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Default implementation of {@link NabehCallerResolver}. Inspects Spring Security's {@code SecurityContextHolder} if
 * available, falls back to {@link CallerScope#ANONYMOUS} when allowed, or throws {@link UnauthenticatedException}.
 */
public class DefaultNabehCallerResolver implements NabehCallerResolver {

    private static final boolean SPRING_SECURITY_PRESENT = ClassUtils.isPresent(
            "org.springframework.security.core.context.SecurityContextHolder",
            DefaultNabehCallerResolver.class.getClassLoader());

    private final boolean allowAnonymous;

    public DefaultNabehCallerResolver(boolean allowAnonymous) {
        this.allowAnonymous = allowAnonymous;
    }

    @Override
    public CallerScope resolveCaller(@Nullable HttpServletRequest request) throws UnauthenticatedException {
        if (request == null) {
            return CallerScope.HOST;
        }

        if (SPRING_SECURITY_PRESENT) {
            String actorId = SpringSecurityHelper.resolveActorId();
            if (actorId != null) {
                return new CallerScope(actorId, null);
            }
        }

        if (allowAnonymous) {
            return CallerScope.ANONYMOUS;
        }

        throw new UnauthenticatedException(
                "Authentication required: no authenticated actor and allow-anonymous is false");
    }

    private static final class SpringSecurityHelper {
        private static @Nullable String resolveActorId() {
            var context = SecurityContextHolder.getContext();
            if (context == null) {
                return null;
            }
            var auth = context.getAuthentication();
            if (auth == null || !auth.isAuthenticated()) {
                return null;
            }
            if (auth instanceof AnonymousAuthenticationToken) {
                return null;
            }
            String name = auth.getName();
            if (name == null || name.isBlank() || "anonymousUser".equalsIgnoreCase(name)) {
                return null;
            }
            return name;
        }
    }
}
