package io.github.nabehhq.nabeh.notification;

import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.CallerScope;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Resolves the authenticated creator's email address from an incoming HTTP request when saving a schedule (D6).
 */
@FunctionalInterface
public interface CallerEmailResolver {

    Optional<String> resolveEmail(@Nullable HttpServletRequest request, CallerScope caller);
}
