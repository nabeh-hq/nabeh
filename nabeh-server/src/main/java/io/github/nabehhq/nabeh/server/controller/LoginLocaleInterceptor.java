package io.github.nabehhq.nabeh.server.controller;

import java.time.Duration;
import java.util.Objects;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.servlet.HandlerInterceptor;

import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Resolves the active locale on {@code /login} and {@code /login-error} using a single {@code nabeh-locale} cookie.
 * <p>
 * Only persists the cookie when the user explicitly selects a valid {@code ?lang=} tag — never for inferred fallback
 * locales (preventing cookies from shadowing an OIDC {@code locale} claim on first login).
 */
public class LoginLocaleInterceptor implements HandlerInterceptor {

    public static final String COOKIE_NAME = "nabeh-locale";
    public static final String LOCALE_ATTRIBUTE = LoginLocaleInterceptor.class.getName() + ".locale";

    private final LocaleRegistry localeRegistry;
    private final String normalizedWebPath;
    private final boolean cookieSecureConfigured;

    public LoginLocaleInterceptor(LocaleRegistry localeRegistry, String webPath, boolean cookieSecureConfigured) {
        this.localeRegistry = Objects.requireNonNull(localeRegistry, "localeRegistry must not be null");
        this.normalizedWebPath = normalizeWebPath(webPath);
        this.cookieSecureConfigured = cookieSecureConfigured;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String explicit = localeRegistry.normalizeEnabledTag(request.getParameter("lang"));
        if (explicit != null) {
            boolean secure = cookieSecureConfigured || request.isSecure();
            String cookiePath = buildCookiePath(request.getContextPath(), normalizedWebPath);
            ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, explicit).path(cookiePath).sameSite("Lax")
                    .httpOnly(false).secure(secure).maxAge(Duration.ofDays(365)).build();
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
            request.setAttribute(LOCALE_ATTRIBUTE, explicit);
            return true;
        }
        String resolved = resolveFallback(request);
        request.setAttribute(LOCALE_ATTRIBUTE, resolved);
        return true;
    }

    public String resolveFallback(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (COOKIE_NAME.equals(cookie.getName())) {
                    String tag = localeRegistry.normalizeEnabledTag(cookie.getValue());
                    if (tag != null) {
                        return tag;
                    }
                }
            }
        }
        var locales = request.getLocales();
        while (locales != null && locales.hasMoreElements()) {
            String tag = localeRegistry.resolveEnabledTag(locales.nextElement().toLanguageTag());
            if (tag != null) {
                return tag;
            }
        }
        return localeRegistry.enabledTags().contains(localeRegistry.defaultLocale()) ? localeRegistry.defaultLocale()
                : localeRegistry.enabledLocales().getFirst().tag();
    }

    static String buildCookiePath(String contextPath, String normalizedWebPath) {
        String ctx = (contextPath == null || contextPath.isBlank() || "/".equals(contextPath.trim())) ? ""
                : normalizeWebPath(contextPath);
        String combined = ctx + normalizedWebPath;
        return combined.isEmpty() ? "/" : combined;
    }

    static String normalizeWebPath(String webPath) {
        if (webPath == null || webPath.isBlank() || "/".equals(webPath.trim())) {
            return "";
        }
        String normalized = webPath.trim();
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
