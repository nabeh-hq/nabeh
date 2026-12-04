package io.github.nabehhq.nabeh.server.config;

import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

/**
 * Shared {@code JSESSIONID} cookie hardening for Spring Session stores ({@code redis} and {@code jdbc}).
 * <p>
 * Spring Session replaces the servlet container's cookie handling, so the {@code server.servlet.session.cookie.*}
 * settings have to be restated on the {@link CookieSerializer}. The cookie keeps the {@code JSESSIONID} name (the
 * logout handler deletes it by name) and is written as the plain session id.
 */
final class NabehSessionCookies {

    private NabehSessionCookies() {
    }

    static CookieSerializer defaultSerializer(boolean secure) {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName("JSESSIONID");
        serializer.setUseBase64Encoding(false);
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(secure);
        // Lax so the cookie survives the cross-site redirect back from the OIDC IdP.
        serializer.setSameSite("Lax");
        return serializer;
    }
}
