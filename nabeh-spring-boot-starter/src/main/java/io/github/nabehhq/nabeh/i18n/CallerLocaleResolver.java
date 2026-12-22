package io.github.nabehhq.nabeh.i18n;

import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.CallerScope;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Optional extension hook allowing hosts/distributions (such as {@code nabeh-server}) to supply the authenticated
 * caller's preferred locale (e.g. an OIDC {@code locale} claim).
 * <p>
 * Used only for {@code GET /api/me} ({@code preferredLocale}) and as a fallback when creating a schedule without an
 * explicit {@code notifyLocale}. Mirrors {@link io.github.nabehhq.nabeh.notification.CallerEmailResolver}.
 */
@FunctionalInterface
public interface CallerLocaleResolver {

    Optional<String> resolveLocale(@Nullable HttpServletRequest request, CallerScope caller);

    static CallerLocaleResolver noop() {
        return (request, caller) -> Optional.empty();
    }
}
