package io.github.nabehhq.nabeh.server;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.server.security.ServerCallerEmailResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the server's authentication layer: no anonymous access, form login works with the configured in-memory
 * users, CSRF is enforced, and {@code /api/me} leaks nothing but the display name and authorities.
 */
@SpringBootTest
@TestPropertySource(properties = { "nabeh.enabled=false", "nabeh.report.enabled=false",
        "nabeh.security.auth.local.users[0].username=alice", "nabeh.security.auth.local.users[0].password={noop}secret",
        "nabeh.security.auth.local.users[0].email=alice@example.com",
        "nabeh.security.auth.local.users[0].roles=NABEH_USER",
        "spring.autoconfigure.exclude=io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                + "org.springframework.boot.data.jdbc.autoconfigure.DataJdbcAutoConfiguration,"
                + "org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration,"
                + "org.springframework.boot.health.autoconfigure.contributor.DataSourceHealthContributorAutoConfiguration,"
                + "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration,"
                + "org.springframework.boot.data.redis.autoconfigure.health.DataRedisHealthContributorAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.session.SessionAutoConfiguration" })
class NabehSecurityConfigTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ServerCallerEmailResolver emailResolver;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @Test
    void anonymousRequestToApiIsRedirectedToLogin() throws Exception {
        mockMvc.perform(get("/nabeh/api/me")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/nabeh/login")).andExpect(unauthenticated());
    }

    @Test
    void oauth2CallbackPathsArePermitAll() throws Exception {
        // permitAll: no redirect to the login page. Without an OIDC registration there is
        // no handler, so the chain passes the request through to the 404 handler instead
        // of bouncing an unauthenticated caller to /nabeh/login.
        mockMvc.perform(get("/login/oauth2/code/keycloak")).andExpect(status().isNotFound())
                .andExpect(unauthenticated());
    }

    @Test
    void loginPageRendersWithCsrfToken() throws Exception {
        mockMvc.perform(get("/nabeh/login")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Nabeh Sign In")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    void formLoginWithConfiguredUserSucceeds() throws Exception {
        mockMvc.perform(formLogin("/nabeh/login").user("alice").password("secret"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/nabeh"))
                .andExpect(authenticated().withUsername("alice"));
    }

    @Test
    void formLoginWithWrongPasswordIsRejected() throws Exception {
        mockMvc.perform(formLogin("/nabeh/login").user("alice").password("wrong"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/nabeh/login-error"))
                .andExpect(unauthenticated());
    }

    @Test
    void loginPostWithoutCsrfIsForbidden() throws Exception {
        mockMvc.perform(post("/nabeh/login").param("username", "alice").param("password", "secret"))
                .andExpect(status().isForbidden());
    }

    @Test
    void meReturnsDisplayNameAndAuthoritiesOnly() throws Exception {
        mockMvc.perform(get("/nabeh/api/me").with(user("alice").roles("NABEH_USER"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("alice"))
                .andExpect(jsonPath("$.authorities[0]").value("ROLE_NABEH_USER"))
                .andExpect(jsonPath("$.authorities.length()").value(1)).andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.sessionId").doesNotExist());
    }

    @Test
    void authenticatedUserWithoutNabehRoleIsForbidden() throws Exception {
        mockMvc.perform(get("/nabeh/api/me").with(user("bob").roles("OTHER"))).andExpect(status().isForbidden());
    }

    @Test
    void logoutIsPostOnlyAndInvalidatesSession() throws Exception {
        mockMvc.perform(post("/nabeh/logout").with(user("alice").roles("NABEH_USER")).with(csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/nabeh/login"));
    }

    @Test
    void logoutViaGetIsNotWired() throws Exception {
        // The logout filter only maps POST; a GET must not trigger a logout redirect.
        mockMvc.perform(get("/nabeh/logout").with(user("alice").roles("NABEH_USER")))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void logoutWithoutCsrfIsForbidden() throws Exception {
        mockMvc.perform(post("/nabeh/logout").with(user("alice").roles("NABEH_USER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void healthProbeStaysPublic() throws Exception {
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void mcpWithoutCredentialsIsUnauthorizedWithBasicChallenge() throws Exception {
        mockMvc.perform(post("/mcp").contentType("application/json").content("{}")).andExpect(status().isUnauthorized())
                .andExpect(unauthenticated()).andExpect(header().string("WWW-Authenticate", containsString("Basic")));
    }

    @Test
    void mcpRejectsAuthenticatedUserWithoutNabehRole() throws Exception {
        mockMvc.perform(post("/mcp").with(user("bob").roles("OTHER")).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void mcpAcceptsBasicCredentialsAndSkipsCsrf() throws Exception {
        // A valid initialize frame; the point is that Basic auth reaches the endpoint
        // and the MCP chain does not require a CSRF token.
        mockMvc.perform(post("/mcp").with(httpBasic("alice", "secret")).contentType("application/json")
                .accept("application/json", "text/event-stream").content("""
                        {"jsonrpc":"2.0","id":1,"method":"initialize","params":{
                          "protocolVersion":"2025-03-26","capabilities":{},
                          "clientInfo":{"name":"test","version":"1"}}}
                        """)).andExpect(status().isOk()).andExpect(header().exists("Mcp-Session-Id"));
    }

    @Test
    void anonymousDownloadDeepLinkSavesRequestAndResumesAfterFormLogin() throws Exception {
        MvcResult first = mockMvc.perform(get("/nabeh/").queryParam("download", "rep-123"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/nabeh/login")).andReturn();
        MockHttpSession session = (MockHttpSession) first.getRequest().getSession(false);
        assertThat(session).isNotNull();
        assertThat(session.getAttribute("SPRING_SECURITY_SAVED_REQUEST")).isNotNull();

        mockMvc.perform(post("/nabeh/login").session(session).with(csrf()).param("username", "alice").param("password",
                "secret")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("http://localhost/nabeh/?download=rep-123&continue"))
                .andExpect(authenticated().withUsername("alice"));
    }

    @Test
    void nonDownloadAndMalformedOrHppDownloadPathsDoNotSaveRequest() throws Exception {
        for (String[] pair : new String[][] { { "/nabeh/api/me" }, { "/nabeh/" }, { "/nabeh" },
                { "/nabeh/", "rep-1", "rep-2" }, { "/nabeh/", "../bad" } }) {
            var req = get(pair[0]);
            for (int i = 1; i < pair.length; i++) {
                req = req.queryParam("download", pair[i]);
            }
            MvcResult res = mockMvc.perform(req).andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/nabeh/login")).andReturn();
            MockHttpSession session = (MockHttpSession) res.getRequest().getSession(false);
            if (session != null) {
                assertThat(session.getAttribute("SPRING_SECURITY_SAVED_REQUEST")).as("saved request for %s", pair[0])
                        .isNull();
            }
        }
    }

    @Test
    void serverCallerEmailResolverResolvesLocalUserAndVerifiedOidcEmail() {
        CallerScope caller = new CallerScope("alice", "tenant-1");
        try {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("alice", "N/A",
                    List.of(new SimpleGrantedAuthority("ROLE_NABEH_USER"))));
            assertThat(emailResolver.resolveEmail(null, caller)).contains("alice@example.com");

            Instant now = Instant.now();
            OidcIdToken verifiedToken = new OidcIdToken("tok", now, now.plusSeconds(60),
                    Map.of("sub", "sub-1", "email", "oidc@corp.com", "email_verified", true));
            DefaultOidcUser verifiedUser = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_NABEH_USER")),
                    verifiedToken);
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(verifiedUser, "N/A", verifiedUser.getAuthorities()));
            assertThat(emailResolver.resolveEmail(null, caller)).contains("oidc@corp.com");

            OidcIdToken nullVerifiedToken = new OidcIdToken("tok", now, now.plusSeconds(60),
                    Map.of("sub", "sub-2", "email", "implicit@corp.com"));
            DefaultOidcUser nullVerifiedUser = new DefaultOidcUser(
                    List.of(new SimpleGrantedAuthority("ROLE_NABEH_USER")), nullVerifiedToken);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    nullVerifiedUser, "N/A", nullVerifiedUser.getAuthorities()));
            assertThat(emailResolver.resolveEmail(null, caller)).contains("implicit@corp.com");

            OidcIdToken unverifiedToken = new OidcIdToken("tok", now, now.plusSeconds(60),
                    Map.of("sub", "sub-3", "email", "unverified@corp.com", "email_verified", false));
            DefaultOidcUser unverifiedUser = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_NABEH_USER")),
                    unverifiedToken);
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(unverifiedUser, "N/A", unverifiedUser.getAuthorities()));
            assertThat(emailResolver.resolveEmail(null, caller)).isEmpty();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
