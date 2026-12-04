package io.github.nabehhq.nabeh.server;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import jakarta.servlet.http.Cookie;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the XSRF-TOKEN cookie contract the Angular CSRF interceptor depends on.
 * <p>
 * Deliberately isolated in its own Spring context (unique property below) and free of
 * {@code SecurityMockMvcRequestPostProcessors.csrf()}: that post-processor permanently swaps the shared
 * {@code CsrfFilter}'s token repository for a session-backed test repository via reflection, which would suppress the
 * cookie for every later request in the same context.
 */
@SpringBootTest
@TestPropertySource(properties = { "nabeh.enabled=false", "nabeh.report.enabled=false",
        "nabeh.security.auth.oidc.username-attribute=preferred_username",
        "nabeh.security.auth.local.users[0].username=alice", "nabeh.security.auth.local.users[0].password={noop}secret",
        "nabeh.security.auth.local.users[0].roles=NABEH_USER",
        "spring.autoconfigure.exclude=io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                + "org.springframework.boot.data.jdbc.autoconfigure.DataJdbcAutoConfiguration,"
                + "org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration,"
                + "org.springframework.boot.health.autoconfigure.contributor.DataSourceHealthContributorAutoConfiguration" })
class NabehCsrfCookieTests {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @Test
    void xsrfCookieIsJsReadable() throws Exception {
        // Angular reads XSRF-TOKEN from document.cookie, so it must NOT be HttpOnly.
        // (SameSite=Lax is set via CookieCsrfTokenRepository#setCookieCustomizer; it cannot be
        // asserted here because MockHttpServletResponse only serializes SameSite for its own
        // MockCookie, not for the jakarta Cookie that Spring Security hands to addCookie.)
        MvcResult result = mockMvc.perform(get("/nabeh/login")).andExpect(status().isOk()).andReturn();

        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertThat(cookie, is(notNullValue()));
        assertThat(cookie.isHttpOnly(), is(false));

        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie, is(notNullValue()));
        assertThat(setCookie, containsString("XSRF-TOKEN="));
        assertThat(setCookie, not(containsString("HttpOnly")));
    }

    /**
     * End-to-end contract the embedded Angular app depends on: after form login, the SPA page load re-issues the
     * XSRF-TOKEN cookie (Spring Security deletes it when the token rotates on login) and the <em>raw</em> cookie value
     * is accepted in the {@code X-XSRF-TOKEN} header.
     */
    @Test
    void spaCanPostWithRawCookieTokenAfterLogin() throws Exception {
        MvcResult loginPage = mockMvc.perform(get("/nabeh/login")).andExpect(status().isOk()).andReturn();

        Cookie token = loginPage.getResponse().getCookie("XSRF-TOKEN");
        assertThat(token, is(notNullValue()));

        MvcResult login = mockMvc
                .perform(post("/nabeh/login").cookie(token).param("username", "alice").param("password", "secret")
                        .param("_csrf", token.getValue()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/nabeh")).andReturn();

        // Login rotates the token and clears the cookie. The next request — e.g. the static SPA
        // index load or this JSON call, neither of which renders the token — must re-issue it.
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        MvcResult me = mockMvc.perform(get("/nabeh/api/me").session(session)).andExpect(status().isOk()).andReturn();

        Cookie fresh = me.getResponse().getCookie("XSRF-TOKEN");
        assertThat(fresh, is(notNullValue()));

        // Raw cookie value in the header: exactly what the Angular CSRF interceptor sends.
        mockMvc.perform(post("/nabeh/logout").session(session).cookie(fresh).header("X-XSRF-TOKEN", fresh.getValue()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/nabeh/login"));
    }
}
