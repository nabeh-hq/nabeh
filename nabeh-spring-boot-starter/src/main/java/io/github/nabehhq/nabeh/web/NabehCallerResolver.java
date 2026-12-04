package io.github.nabehhq.nabeh.web;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves the authenticated {@link CallerScope} for an incoming request.
 */
@FunctionalInterface
public interface NabehCallerResolver {

    /**
     * Resolves the caller scope from the current HTTP request or returns {@link CallerScope#HOST} for in-process
     * invocations.
     *
     * @param request
     *            the current HTTP request, or null for in-process / background tasks
     *
     * @return the resolved {@link CallerScope}
     *
     * @throws UnauthenticatedException
     *             if the request has no valid credentials and anonymous access is disabled
     */
    CallerScope resolveCaller(@Nullable HttpServletRequest request) throws UnauthenticatedException;
}
