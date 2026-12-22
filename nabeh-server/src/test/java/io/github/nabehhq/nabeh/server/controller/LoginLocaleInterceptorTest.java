package io.github.nabehhq.nabeh.server.controller;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.server.security.ServerCallerLocaleResolver;
import jakarta.servlet.http.Cookie;

import static org.assertj.core.api.Assertions.assertThat;

class LoginLocaleInterceptorTest {

    private final LocaleRegistry registry = LocaleRegistry.loadDefault();
    private final LoginLocaleInterceptor interceptor = new LoginLocaleInterceptor(registry, "/nabeh", false);

    @Test
    void setsCookieOnlyOnExplicitValidLangParamAndNotOnFallback() {
        MockHttpServletRequest explicit = new MockHttpServletRequest("GET", "/nabeh/login");
        explicit.setParameter("lang", "ar");
        MockHttpServletResponse explicitRes = new MockHttpServletResponse();
        interceptor.preHandle(explicit, explicitRes, new Object());
        assertThat(explicit.getAttribute(LoginLocaleInterceptor.LOCALE_ATTRIBUTE)).isEqualTo("ar");
        assertThat(explicitRes.getHeader(HttpHeaders.SET_COOKIE)).contains("nabeh-locale=ar").contains("Path=/nabeh")
                .contains("SameSite=Lax");

        MockHttpServletRequest fallback = new MockHttpServletRequest("GET", "/nabeh/login");
        fallback.addHeader("Accept-Language", "ar-EG,ar;q=0.9");
        MockHttpServletResponse fallbackRes = new MockHttpServletResponse();
        interceptor.preHandle(fallback, fallbackRes, new Object());
        assertThat(fallback.getAttribute(LoginLocaleInterceptor.LOCALE_ATTRIBUTE)).isEqualTo("ar");
        assertThat(fallbackRes.getHeader(HttpHeaders.SET_COOKIE)).isNull();

        MockHttpServletRequest tampered = new MockHttpServletRequest("GET", "/nabeh/login-error");
        tampered.setParameter("lang", "xx");
        tampered.setCookies(new Cookie("nabeh-locale", "ja"));
        MockHttpServletResponse tamperedRes = new MockHttpServletResponse();
        interceptor.preHandle(tampered, tamperedRes, new Object());
        assertThat(tampered.getAttribute(LoginLocaleInterceptor.LOCALE_ATTRIBUTE)).isEqualTo("en");
        assertThat(tamperedRes.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    }

    @Test
    void serverCallerLocaleResolverValidatesOidcLocaleClaim() {
        ServerCallerLocaleResolver resolver = new ServerCallerLocaleResolver(registry);
        try {
            OidcIdToken validToken = new OidcIdToken("tok", Instant.now(), Instant.now().plusSeconds(60),
                    Map.of("sub", "u1", "locale", "ar_EG"));
            DefaultOidcUser validUser = new DefaultOidcUser(List.of(), validToken);
            // ar-EG is not an enabled exact tag -> empty; ar is enabled -> "ar"
            TestingAuthenticationToken auth1 = new TestingAuthenticationToken(validUser, "n/a", "ROLE_NABEH_USER");
            SecurityContextHolder.getContext().setAuthentication(auth1);
            assertThat(resolver.resolveLocale(new MockHttpServletRequest(), new CallerScope("u1"))).isEmpty();

            OidcIdToken arToken = new OidcIdToken("tok2", Instant.now(), Instant.now().plusSeconds(60),
                    Map.of("sub", "u2", "locale", "ar"));
            DefaultOidcUser arUser = new DefaultOidcUser(List.of(), arToken);
            TestingAuthenticationToken auth2 = new TestingAuthenticationToken(arUser, "n/a", "ROLE_NABEH_USER");
            SecurityContextHolder.getContext().setAuthentication(auth2);
            assertThat(resolver.resolveLocale(new MockHttpServletRequest(), new CallerScope("u2"))).contains("ar");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
