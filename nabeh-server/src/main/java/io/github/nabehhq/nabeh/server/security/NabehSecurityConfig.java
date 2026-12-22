package io.github.nabehhq.nabeh.server.security;

import java.io.IOException;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import io.github.nabehhq.nabeh.server.config.NabehAuthProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Security filter chain for the runnable Nabeh server.
 * <p>
 * The {@code nabeh-spring-boot-starter} stays authentication-agnostic: it only resolves the caller from whatever
 * {@code Authentication} the host established. All authentication wiring lives here so integrators embedding the
 * starter can bring their own IdP untouched.
 * <p>
 * Two browser login paths establish the same server-side session:
 * <ul>
 * <li>local form login at {@code /nabeh/login} (users from {@code nabeh.security.auth.local.*})</li>
 * <li>OIDC authorization-code login when {@code nabeh.security.auth.oidc.enabled=true}</li>
 * </ul>
 * No token (access token, id token, JWT) is ever returned to the browser. The browser only holds {@code JSESSIONID}
 * (HttpOnly) and {@code XSRF-TOKEN} (readable by the Angular CSRF interceptor). The MCP endpoint adds a separate
 * stateless HTTP Basic path; see {@link #nabehMcpFilterChain}.
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(NabehAuthProperties.class)
public class NabehSecurityConfig {

    private static final Pattern DOWNLOAD_REPORT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    /**
     * MCP clients are not browsers: they cannot follow the login form or mint a CSRF token. The streamable HTTP
     * endpoint therefore has its own stateless chain with HTTP Basic and no CSRF, accepting Nabeh users and the
     * machine-only {@code NABEH_MCP} role. Keep it ahead of the browser chain (lower {@code @Order} wins) so
     * {@code /mcp} never falls through to the form-login redirect.
     */
    @Bean
    @Order(40)
    public SecurityFilterChain nabehMcpFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/mcp", "/mcp/**").authorizeHttpRequests(auth -> auth
                // NABEH_MCP is the dedicated role for a machine account that must not
                // reach the chat UI. NABEH_USER/NABEH_ADMIN keep human accounts working.
                .anyRequest().hasAnyRole("NABEH_USER", "NABEH_ADMIN", "NABEH_MCP"))
                .httpBasic(basic -> basic.realmName("Nabeh MCP")).csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable);

        return http.build();
    }

    @Bean
    @Order(50)
    public SecurityFilterChain nabehFilterChain(HttpSecurity http, NabehAuthProperties authProps,
            ObjectProvider<SessionRegistry> sessionRegistry, @Value("${nabeh.web.path:/nabeh}") String webPath)
            throws Exception {
        String normalizedWebPath = normalizeWebPath(webPath);
        String defaultSuccessTarget = normalizedWebPath.isEmpty() ? "/" : normalizedWebPath;
        String loginPath = normalizedWebPath + "/login";
        String loginErrorPath = normalizedWebPath + "/login-error";
        String logoutPath = normalizedWebPath + "/logout";
        String apiPattern = normalizedWebPath + "/api/**";
        String webPattern = normalizedWebPath.isEmpty() ? "/**" : normalizedWebPath + "/**";
        HttpSessionRequestCache requestCache = new HttpSessionRequestCache();
        requestCache.setRequestMatcher(downloadDeepLinkMatcher(normalizedWebPath));

        // No securityMatcher: nabeh-server is a standalone distribution, Nabeh is the whole app.
        // Covering every path also covers the OAuth2 endpoints the OIDC flow redirects through
        // (/oauth2/authorization/**, /login/oauth2/code/**).
        http.authorizeHttpRequests(auth -> auth
                .requestMatchers(loginPath, loginErrorPath, "/oauth2/authorization/**", "/login/oauth2/code/**",
                        "/error")
                .permitAll().requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers(apiPattern).hasAnyRole("NABEH_USER", "NABEH_ADMIN").requestMatchers(webPattern)
                .hasAnyRole("NABEH_USER", "NABEH_ADMIN").anyRequest().authenticated())
                .requestCache(cache -> cache.requestCache(requestCache))
                .formLogin(form -> form.loginPage(loginPath).loginProcessingUrl(loginPath)
                        .defaultSuccessUrl(defaultSuccessTarget, false).failureUrl(loginErrorPath).permitAll())
                .logout(logout -> logout.logoutUrl(logoutPath) // POST only: CSRF guarded
                        .logoutSuccessUrl(loginPath).invalidateHttpSession(true).deleteCookies("JSESSIONID")
                        .clearAuthentication(true))
                .csrf(csrf -> {
                    CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
                    // Lax (not Strict) so the cookie survives the cross-site redirect back from the
                    // IdP during OIDC login; the token is still never sent cross-site on POST.
                    repository.setCookieCustomizer(cookie -> cookie.sameSite("Lax"));
                    csrf.csrfTokenRepository(repository);
                    // The embedded Angular app reads the raw token from the XSRF-TOKEN cookie and
                    // echoes it in X-XSRF-TOKEN. The default XorCsrfTokenRequestAttributeHandler only
                    // accepts the masked token rendered into server-side HTML, which would reject
                    // every SPA POST with 403, so use the plain handler (cookie-to-header contract).
                    csrf.csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler());
                }).sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                        .sessionConcurrency(concurrency -> {
                            concurrency.maximumSessions(10).maxSessionsPreventsLogin(false); // last-wins; set true for
                                                                                             // strict single session
                            // With nabeh.session.store=redis or jdbc the registry is backed by the shared store, so
                            // the limit holds across replicas; otherwise Spring Security's per-JVM default.
                            sessionRegistry.ifAvailable(concurrency::sessionRegistry);
                        }));

        if (authProps.getOidc().isEnabled()) {
            http.oauth2Login(oauth2 -> oauth2.loginPage(loginPath).defaultSuccessUrl(defaultSuccessTarget, false));
        }

        // Spring Security removes the XSRF-TOKEN cookie when a login succeeds (token rotation)
        // and only writes it again when the token is subscribed. The SPA's index.html is a plain
        // static file that never touches it, so without this filter Angular would boot with no
        // CSRF token and every POST would be rejected. Subscribing here issues the cookie on the
        // first page load after login (and keeps it alive afterwards).
        http.addFilterAfter(new CsrfCookieFilter(), AnonymousAuthenticationFilter.class);

        return http.build();
    }

    /**
     * Forces the deferred CSRF token to be resolved on every request so {@code CookieCsrfTokenRepository} writes the
     * {@code XSRF-TOKEN} cookie even for responses that do not render it (e.g. the static Angular index page or a REST
     * redirect).
     */
    private static final class CsrfCookieFilter extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain filterChain) throws ServletException, IOException {
            CsrfToken csrfToken = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            if (csrfToken != null) {
                // Reading the token triggers generation + cookie rendering when absent.
                csrfToken.getToken();
            }
            filterChain.doFilter(request, response);
        }
    }

    private static RequestMatcher downloadDeepLinkMatcher(String normalizedWebPath) {
        String pathWithSlash = normalizedWebPath.isEmpty() ? "/" : normalizedWebPath + "/";
        return request -> {
            if (!"GET".equalsIgnoreCase(request.getMethod())) {
                return false;
            }
            String contextPath = request.getContextPath() == null ? "" : request.getContextPath();
            String uri = request.getRequestURI();
            String path = uri != null && uri.startsWith(contextPath) ? uri.substring(contextPath.length()) : uri;
            boolean pathMatches = (!normalizedWebPath.isEmpty() && normalizedWebPath.equals(path))
                    || pathWithSlash.equals(path) || (normalizedWebPath.isEmpty() && "".equals(path));
            if (!pathMatches) {
                return false;
            }
            Map<String, String[]> params = request.getParameterMap();
            if (params.size() != 1) {
                return false;
            }
            String[] values = request.getParameterValues("download");
            return values != null && values.length == 1 && values[0] != null
                    && DOWNLOAD_REPORT_ID_PATTERN.matcher(values[0]).matches();
        };
    }

    private static String normalizeWebPath(String webPath) {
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

    /**
     * Required for concurrent-session control: Spring Security listens to session lifecycle events to keep the
     * {@code SessionRegistry} honest on logout and expiry.
     */
    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }
}
