# Nabeh Authentication Layer — Design Document

| | |
|---|---|
| **Status** | Implemented |
| **Version** | 1.1 |
| **Date** | 2026-11-09 |
| **Audience** | Implementers of the auth filter chain, login controller, OIDC role mapping, and Angular UI changes |
| **Supersedes** | — |
| **Does not supersede** | `SqlGuard` AST verification, `CallerScope`, `DefaultNabehCallerResolver`, the `/api/ask` contract, [`security.md`](../docs/security.md), or [`report-generation.md`](report-generation.md) |

### Revision History

| Version | Date | Change |
|---|---|---|
| 0.1 | 2026-10-28 | Initial design. Server-side session, form login, OIDC integration, Angular UI changes. |
| 0.2 | 2026-10-28 | Address design review: fix Spring Security 7 `sessionConcurrency` API (B1); replace `thymeleaf-extras-springsecurity6` with `springsecurity7` (B2); document existing `SecurityConfig.class` replacement (B3); implement `resolveDisplayName()` (B4); populate `oidcEnabled` model attribute in controller (B5); replace `*ngIf` with Angular 20 `@if` control flow (B6); fix logout 302 handling in `AuthService` (B7); drop `securityMatcher` for standalone server and cover OAuth2 callback paths (G2); add `@Order` (G1); document `APP_INITIALIZER` redirect assumption (G3); add SSE session-expiry handling (G4); add doc metadata header (I1); use `nabeh.security.auth.*` namespace (I2); note Spring Boot auto-configured `PasswordEncoder` (I3); implement `NabehOidcRoleGranter.mapAuthorities()` (I4); use self-contained login styles (I5); use `DelegatingPasswordEncoder` (I6); change `XSRF-TOKEN` SameSite from `Strict` to `Lax` (I7); remove PKCE from confidential-client diagram (I8); acknowledge starter-scope exception for Angular auth (I9); add secrets checklist item (I10); cover `nabeh-demo` migration (I11). |
| 1.0 | 2026-10-28 | Implemented. Deviations from v0.2: `thymeleaf-extras-springsecurity7` is not published on Maven Central (and the template uses no `sec:` attributes), so it is not a dependency; `spring-session-data-redis` is not shipped because its presence silently replaces the servlet session store — clustered deployments add it themselves (documented in `application.properties`); `/nabeh/api/me` answers `401` instead of throwing `UnauthenticatedException` (no controller advice covers this controller); `provideAppInitializer` replaces the deprecated `APP_INITIALIZER` (Angular 20); `/error` and `/actuator/health/**` are `permitAll()` so error dispatches and Helm probes keep working; the local `UserDetailsService` is always registered (empty user list = IdP-only) to suppress Boot's generated random `user` account. |
| 1.1 | 2026-11-09 | Clustered sessions: `nabeh.session.store=redis` (default `memory`) puts `HttpSession` in Redis via `NabehRedisSessionConfig` (bare `spring-session-data-redis`, indexed repository, cluster-wide `SessionRegistry`), so form login and the OIDC authorization-request round trip work across replicas. |
| 1.2 | 2026-12-03 | Redis-free clustered sessions: `nabeh.session.store=jdbc` puts `HttpSession` in Nabeh's writable persistence database (`nabehPersistenceDataSource`) via `NabehJdbcSessionConfig` (bare `spring-session-jdbc`, `JdbcIndexedSessionRepository`, cluster-wide `SessionRegistry`, Liquibase `session-jdbc` context), plus fail-fast validation for unknown `nabeh.session.store` values. |
| 1.1 | 2026-10-29 | Fix the SPA CSRF contract found during Docker verification: use the plain `CsrfTokenRequestAttributeHandler` (the default XOR handler only accepts server-rendered masked tokens, so Angular's raw `X-XSRF-TOKEN` from the cookie was rejected with `403`), and add a `CsrfCookieFilter` that re-issues `XSRF-TOKEN` after login token rotation — otherwise the static `index.html` load leaves the SPA without a CSRF cookie. |

---

> [!IMPORTANT]
> **Scope**: `nabeh-server` module only. The `nabeh-spring-boot-starter` stays authentication-agnostic; all auth wiring lives in the runnable server so enterprise integrators can substitute their own IdP without forking the library.
>
> **Exception**: The Angular SPA embedded in `nabeh-spring-boot-starter/src/main/webapp` receives a thin `AuthService` and navbar changes. These are presentation-only (display name + logout button) and have no Spring dependency — when no auth is configured by the host app, the `/api/me` call simply fails and the UI renders without a user chip. This is a pragmatic exception: the SPA must render the user identity regardless of which auth mechanism was wired by the consuming server module.

---

## 1. Goals & Non-Goals

| Goal | Non-Goal |
|---|---|
| Remove anonymous access from `nabeh-server` (`nabeh.security.allow-anonymous=false`) | Changing any `nabeh-spring-boot-starter` autoconfiguration |
| Server-side session — **no JWT sent to the Angular SPA** | Adding JWT/Bearer token support (out of scope) |
| Local form login (username + password) out of the box | SSO between multiple Nabeh instances |
| Keycloak / any OIDC IdP as a **drop-in swap** via Spring Security OAuth2 Login | Building a custom IdP |
| Angular navbar shows the logged-in display name + Logout button | Role-based feature gating in the UI |
| CSRF token cookie kept alive (already in place) | Changing the CSRF mechanism |
| Audit checklist items enforced at startup | Runtime privilege escalation detection |

---

## 2. Threat Model Change

**Before**: `nabeh.security.allow-anonymous=true` in `application.properties`. Any unauthenticated caller can reach `/nabeh/api/**` and submit unlimited SQL-generation requests.

**After**: Every HTTP request to `/nabeh/**` must carry a valid server-side session. The session is established either through local form login or OIDC redirect. No token is ever returned to the browser; all state lives in the `HttpSession` managed by Spring Session.

---

## 3. Architecture Overview

```mermaid
flowchart TD
    Browser -->|HTTPS| LB[Reverse Proxy / Load Balancer]
    LB --> SpringBoot[nabeh-server\nSpring Boot 4]

    subgraph nabeh-server
        SC[SecurityFilterChain\nNabehSecurityConfig]
        SC --> FormLogin[Local Form Login\n/nabeh/login]
        SC --> OidcLogin[OIDC Login\nKeycloak / Entra / Okta]
        SC --> Protected["/nabeh/api/**\n/nabeh/**"]
        FormLogin --> Session[(HttpSession\nRedis or In-Memory)]
        OidcLogin --> Session
        Protected -->|resolve actor| CallerResolver[DefaultNabehCallerResolver\nreads SecurityContext]
    end

    subgraph Optional
        Keycloak[(Keycloak / OIDC IdP)]
        OidcLogin <-->|Authorization Code + state| Keycloak
    end

    Session -.->|JSESSIONID cookie| Browser
    Browser -.->|XSRF-TOKEN cookie| Browser
```

**Key principle**: The browser holds only two cookies — `JSESSIONID` (HttpOnly, Secure) and `XSRF-TOKEN` (readable by JS for the CSRF header). No `access_token`, no `id_token`, no JWT is ever written to local storage or a cookie.

> [!NOTE]
> The diagram labels the OAuth2 flow as "Authorization Code + state" (not PKCE). `nabeh-server` is a **confidential client** (it holds a `client-secret`), so Spring Security uses the standard Authorization Code grant. PKCE is for public clients that cannot store a secret. If a deployment uses a public client registration (`client-authentication-method=none`), Spring Security adds PKCE automatically — no config change here.

---

## 4. Server-Side Components

### 4.0 Existing `SecurityConfig` — Replacement Notice

> [!WARNING]
> The `nabeh-server` target directory already contains a compiled `io.github.nabehhq.nabeh.server.SecurityConfig` class with its own `SecurityFilterChain` bean (form login, CSRF, logout). The source file is no longer in `src/main/java` but the compiled class survives in `target/`.
>
> **Action required**: run `./mvnw -pl nabeh-server clean` before implementing this design. The new `NabehSecurityConfig` class replaces `SecurityConfig` entirely. Having two `SecurityFilterChain` beans both matching the same paths will cause a startup conflict.

### 4.1 New File: `NabehSecurityConfig.java`

**Location**: `nabeh-server/src/main/java/io/github/nabehhq/nabeh/server/NabehSecurityConfig.java`

**Responsibilities**:
- Declare the `SecurityFilterChain` bean with `@Order(50)` to coexist with any host-defined chains
- Guard all paths behind authentication (no `securityMatcher` — `nabeh-server` is a standalone distribution where Nabeh _is_ the host app)
- Configure form login with a custom login page at `/nabeh/login`
- Configure OAuth2 Login (conditionally enabled via `nabeh.security.auth.oidc.enabled`)
- Set the post-login redirect to `/nabeh`
- Configure logout at `/nabeh/logout` (POST, CSRF-protected) with session invalidation and cookie clearing
- Register `CookieCsrfTokenRepository.withHttpOnlyFalse()`
- Register `HttpSessionEventPublisher` for session registry awareness

```java
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(NabehAuthProperties.class)
public class NabehSecurityConfig {

    @Bean
    @Order(50)
    public SecurityFilterChain nabehFilterChain(HttpSecurity http,
                                                 NabehAuthProperties authProps) throws Exception {
        // No securityMatcher — nabeh-server is the host app; this chain handles all paths.
        // The OAuth2 callback paths (/oauth2/authorization/*, /login/oauth2/code/*)
        // must be covered by this chain for the OIDC flow to work.
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(
                    "/nabeh/login", "/nabeh/login-error",
                    "/oauth2/authorization/**", "/login/oauth2/code/**"
                ).permitAll()
                .requestMatchers("/nabeh/api/**").hasAnyRole("NABEH_USER", "NABEH_ADMIN")
                .requestMatchers("/nabeh/**").hasAnyRole("NABEH_USER", "NABEH_ADMIN")
                .requestMatchers("/actuator/health/**").permitAll()
                .anyRequest().authenticated()
            )
            .formLogin(form -> form
                .loginPage("/nabeh/login")
                .loginProcessingUrl("/nabeh/login")
                .defaultSuccessUrl("/nabeh", true)
                .failureUrl("/nabeh/login-error")
                .permitAll()
            )
            .logout(logout -> logout
                .logoutUrl("/nabeh/logout")          // POST only (CSRF guard)
                .logoutSuccessUrl("/nabeh/login")
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID")
                .clearAuthentication(true)
            )
            .csrf(csrf -> {
                CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
                // Lax (not Strict) so the cookie survives the OIDC callback redirect from the IdP.
                repository.setCookieCustomizer(cookie -> cookie.sameSite("Lax"));
                csrf.csrfTokenRepository(repository);
                // Angular echoes the raw cookie value in X-XSRF-TOKEN; the default XOR handler
                // only accepts server-rendered masked tokens and would reject every SPA POST.
                csrf.csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler());
            })
            .sessionManagement(sess -> sess
                .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                .sessionConcurrency(concurrency -> concurrency
                    .maximumSessions(10)
                    .maxSessionsPreventsLogin(false)    // last-wins; change to true for strict
                )
            );

        // Conditionally wire OAuth2 login
        if (authProps.getOidc().isEnabled()) {
            http.oauth2Login(oauth2 -> oauth2
                .loginPage("/nabeh/login")
                .defaultSuccessUrl("/nabeh", true)
            );
        }

        // Login rotates and clears XSRF-TOKEN; the static SPA index never renders it, so
        // subscribe to the deferred token on every request to keep the cookie alive.
        http.addFilterAfter(new CsrfCookieFilter(), AnonymousAuthenticationFilter.class);

        return http.build();
    }

    /**
     * Required for concurrent session control: Spring Security uses session
     * events to detect logout/expiry and update the SessionRegistry.
     */
    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }
}
```

> [!NOTE]
> No `securityMatcher` is used because `nabeh-server` is a standalone distribution — Nabeh _is_ the entire application. This ensures the OAuth2 callback paths (`/oauth2/authorization/**`, `/login/oauth2/code/**`) are covered by this chain. If you embed the starter in a larger host app with its own security chain, add `@Order` priority or a `securityMatcher` scoped to `/nabeh/**` on the host chain.

---

### 4.2 New File: `NabehAuthProperties.java`

**Location**: `nabeh-server/src/main/java/io/github/nabehhq/nabeh/server/NabehAuthProperties.java`

> [!NOTE]
> This uses the `nabeh.security.auth` namespace to nest cleanly under the existing `nabeh.security.*` namespace from the starter's `NabehProperties` (which owns `nabeh.security.allow-anonymous`). This avoids a parallel top-level `nabeh.auth.*` that could confuse operators.

```java
@ConfigurationProperties(prefix = "nabeh.security.auth")
public class NabehAuthProperties {

    /** Local form-login user store (dev / self-hosted). */
    private final Local local = new Local();

    /** OIDC / OAuth2 IdP integration (Keycloak, Entra, Okta, …). */
    private final Oidc oidc = new Oidc();

    // getters …

    public static class Local {
        /** List of in-memory users for non-OIDC deployments. */
        private List<LocalUser> users = List.of();
        // getters / setters …
    }

    public static class LocalUser {
        private String username;
        private String password;          // DelegatingPasswordEncoder format: {bcrypt}$2a$12$...
        private List<String> roles = List.of("NABEH_USER");
        // getters / setters …
    }

    public static class Oidc {
        private boolean enabled = false;
        /** Principal attribute to use as the Nabeh actor ID (default: preferred_username). */
        private String usernameAttribute = "preferred_username";
        /** Role attribute from the OIDC claims to map to Spring roles. */
        private String rolesAttribute    = "realm_access.roles";
        // getters / setters …
    }
}
```

---

### 4.3 New File: `NabehUserDetailsConfig.java`

Provides a `DelegatingPasswordEncoder`-backed `InMemoryUserDetailsManager` when OIDC is disabled. Used only for local-login mode.

```java
@Configuration
@ConditionalOnProperty(name = "nabeh.security.auth.oidc.enabled", havingValue = "false", matchIfMissing = true)
public class NabehUserDetailsConfig {

    @Bean
    @ConditionalOnMissingBean(UserDetailsService.class)
    public UserDetailsService nabehUserDetailsService(NabehAuthProperties props) {
        var users = props.getLocal().getUsers().stream()
            .map(u -> User.withUsername(u.getUsername())
                .password(u.getPassword())          // {bcrypt}$2a$12$... format
                .roles(u.getRoles().toArray(String[]::new))
                .build())
            .toList();
        return new InMemoryUserDetailsManager(users);
    }

    /**
     * DelegatingPasswordEncoder supports {bcrypt}, {scrypt}, {argon2}, etc.
     * Spring Boot 4 auto-configures one when spring-boot-starter-security is present,
     * but we declare it explicitly for clarity and to ensure the {bcrypt} prefix in
     * config properties is correctly handled.
     */
    @Bean
    @ConditionalOnMissingBean
    public PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }
}
```

> [!NOTE]
> Spring Boot 4 auto-configures a `PasswordEncoder` when `spring-boot-starter-security` is on the classpath. The `@ConditionalOnMissingBean` ensures this bean only activates when the auto-configured one is absent (e.g. testing scenarios). The `DelegatingPasswordEncoder` interprets the `{bcrypt}` prefix in the password property, so `nabeh.security.auth.local.users[0].password={bcrypt}$2a$12$...` works correctly.

---

### 4.4 New File: `NabehOidcRoleGranter.java`

Maps Keycloak realm roles (or any OIDC `roles` claim) to Spring `GrantedAuthority` so the `hasRole("NABEH_USER")` check passes without custom `UserDetails`.

```java
@Component
@ConditionalOnProperty("nabeh.security.auth.oidc.enabled")
public class NabehOidcRoleGranter implements GrantedAuthoritiesMapper {

    private static final String ROLE_PREFIX = "ROLE_";
    private final String rolesAttribute;

    public NabehOidcRoleGranter(NabehAuthProperties props) {
        this.rolesAttribute = props.getOidc().getRolesAttribute();
    }

    @Override
    public Collection<? extends GrantedAuthority> mapAuthorities(
            Collection<? extends GrantedAuthority> authorities) {
        Set<GrantedAuthority> mapped = new LinkedHashSet<>();

        for (GrantedAuthority authority : authorities) {
            // Preserve any authorities already mapped by Spring (e.g. OIDC_USER)
            mapped.add(authority);

            // Extract roles from OidcUserAuthority claims
            if (authority instanceof OidcUserAuthority oidcAuth) {
                Map<String, Object> claims = oidcAuth.getIdToken().getClaims();
                Collection<String> roles = extractRoles(claims, rolesAttribute);
                for (String role : roles) {
                    String upper = role.toUpperCase(Locale.ROOT);
                    String prefixed = upper.startsWith(ROLE_PREFIX) ? upper : ROLE_PREFIX + upper;
                    mapped.add(new SimpleGrantedAuthority(prefixed));
                }
            }
        }

        return mapped;
    }

    /**
     * Navigates a dot-separated claim path (e.g. "realm_access.roles")
     * to extract a list of role strings from the OIDC token claims.
     */
    @SuppressWarnings("unchecked")
    private static Collection<String> extractRoles(Map<String, Object> claims, String path) {
        String[] segments = path.split("\\.");
        Object current = claims;

        for (String segment : segments) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else {
                return List.of();
            }
        }

        if (current instanceof Collection<?> col) {
            return col.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .toList();
        }

        return List.of();
    }
}
```

---

### 4.5 New Controller: `NabehLoginController.java`

Serves the login page (Thymeleaf template) and the `/nabeh/api/me` endpoint for the Angular UI.

```java
@Controller
@RequestMapping("${nabeh.web.path:/nabeh}")
public class NabehLoginController {

    private final NabehAuthProperties authProps;

    public NabehLoginController(NabehAuthProperties authProps) {
        this.authProps = authProps;
    }

    /** GET /nabeh/login — render login form. */
    @GetMapping("/login")
    public String loginPage(Model model) {
        model.addAttribute("oidcEnabled", authProps.getOidc().isEnabled());
        return "nabeh/login";   // classpath:/templates/nabeh/login.html
    }

    /** GET /nabeh/login-error — render login form with error flag. */
    @GetMapping("/login-error")
    public String loginError(Model model) {
        model.addAttribute("loginError", true);
        model.addAttribute("oidcEnabled", authProps.getOidc().isEnabled());
        return "nabeh/login";
    }

    /**
     * GET /nabeh/api/me — returns the current user's display name and roles.
     * Called once on Angular app startup; no JWT is sent.
     */
    @GetMapping("/api/me")
    @ResponseBody
    public MeResponse me(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new UnauthenticatedException("Not authenticated");
        }
        return new MeResponse(
            resolveDisplayName(authentication),
            authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList()
        );
    }

    /**
     * Extracts a human-readable display name from the authentication principal.
     * For OIDC users: reads the configured username attribute (e.g. preferred_username).
     * For local form-login users: returns authentication.getName().
     */
    private String resolveDisplayName(Authentication authentication) {
        if (authentication.getPrincipal() instanceof OidcUser oidcUser) {
            String attr = authProps.getOidc().getUsernameAttribute();
            String name = oidcUser.getAttribute(attr);
            if (name != null && !name.isBlank()) {
                return name;
            }
            // Fallback chain: full name → email → sub
            String fullName = oidcUser.getFullName();
            if (fullName != null && !fullName.isBlank()) return fullName;
            String email = oidcUser.getEmail();
            if (email != null && !email.isBlank()) return email;
            return oidcUser.getSubject();
        }
        return authentication.getName();
    }

    public record MeResponse(String displayName, List<String> authorities) {}
}
```

> [!IMPORTANT]
> `/nabeh/api/me` returns only `displayName` and `authorities`. It never returns the session token, the OIDC `access_token`, or the raw principal object. The Angular app renders the display name from this response — **no token reaches the browser**.

---

### 4.6 Login Page Template: `login.html` (Thymeleaf)

**Location**: `nabeh-server/src/main/resources/templates/nabeh/login.html`

Minimal, accessible, RTL-aware. Uses **self-contained CSS** — not the Angular bundle's fingerprinted `styles-HASH.css` which is an unpredictable path.

```html
<!DOCTYPE html>
<html lang="en" xmlns:th="http://www.thymeleaf.org">
<head>
  <meta charset="UTF-8"/>
  <meta name="viewport" content="width=device-width, initial-scale=1.0"/>
  <title>Nabeh — Sign In</title>
  <style>
    /* Self-contained login styles — no dependency on Angular bundle */
    :root {
      --login-bg: #f8f9fa; --login-card: #fff; --login-border: #ced4da;
      --login-primary: #6366f1; --login-error: #ef4444; --login-muted: #94a3b8;
      --login-text: #1e293b;
    }
    @media (prefers-color-scheme: dark) {
      :root {
        --login-bg: #0f172a; --login-card: #1e293b; --login-border: #334155;
        --login-primary: #818cf8; --login-error: #f87171; --login-muted: #64748b;
        --login-text: #f1f5f9;
      }
    }
    body { display:flex; align-items:center; justify-content:center;
           min-height:100vh; margin:0; font-family:system-ui,sans-serif;
           background:var(--login-bg); color:var(--login-text); }
    .login-card { background:var(--login-card);
                  border-radius:12px; padding:2.5rem;
                  width:min(420px,90vw); box-shadow:0 4px 24px rgba(0,0,0,.06); }
    .login-card h2 { margin:0 0 1.5rem; font-size:1.4rem; }
    .field { display:flex; flex-direction:column; gap:.4rem; margin-bottom:1.2rem; }
    .field label { font-size:.875rem; font-weight:500; }
    .field input { padding:.65rem .9rem; border:1px solid var(--login-border);
                   border-radius:6px; font-size:1rem; width:100%; box-sizing:border-box;
                   background:var(--login-card); color:var(--login-text); }
    .error-msg { color:var(--login-error); font-size:.85rem; margin-bottom:1rem; }
    .submit-btn { width:100%; padding:.75rem; background:var(--login-primary);
                  color:#fff; border:none; border-radius:6px;
                  font-size:1rem; font-weight:600; cursor:pointer; }
    .submit-btn:hover { filter:brightness(1.1); }
    .oidc-divider { text-align:center; margin:1.2rem 0; color:var(--login-muted); font-size:.85rem; }
    .oidc-btn { width:100%; padding:.65rem; border:1px solid var(--login-border);
                border-radius:6px; font-size:.95rem; cursor:pointer; text-decoration:none;
                background:var(--login-card); color:var(--login-text); display:flex;
                align-items:center; justify-content:center; gap:.6rem; }
  </style>
</head>
<body>
  <div class="login-card">
    <h2>🌟 Nabeh Sign In</h2>

    <div class="error-msg" th:if="${loginError}">
      Invalid credentials. Please try again.
    </div>

    <form th:action="@{/nabeh/login}" method="post">
      <input type="hidden" th:name="${_csrf.parameterName}" th:value="${_csrf.token}"/>
      <div class="field">
        <label for="username">Username</label>
        <input id="username" type="text" name="username" autocomplete="username" required autofocus/>
      </div>
      <div class="field">
        <label for="password">Password</label>
        <input id="password" type="password" name="password" autocomplete="current-password" required/>
      </div>
      <button type="submit" class="submit-btn">Sign In</button>
    </form>

    <!-- OIDC block rendered only when nabeh.security.auth.oidc.enabled=true -->
    <th:block th:if="${oidcEnabled}">
      <div class="oidc-divider">or</div>
      <a th:href="@{/oauth2/authorization/keycloak}" class="oidc-btn">
        Sign in with Keycloak
      </a>
    </th:block>
  </div>
</body>
</html>
```

---

## 5. Angular UI Changes

### 5.1 New Service: `AuthService`

**Location**: `nabeh-spring-boot-starter/src/main/webapp/src/app/core/services/auth.service.ts`

```typescript
import { Injectable, inject, signal, computed } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, EMPTY } from 'rxjs';
import { tap, map, catchError } from 'rxjs/operators';
import { ApiService } from './api.service';

export interface CurrentUser {
  displayName: string;
  authorities: string[];
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);

  readonly currentUser = signal<CurrentUser | null>(null);
  readonly isAuthenticated = computed(() => this.currentUser() !== null);

  /**
   * Called once at app startup via APP_INITIALIZER.
   *
   * On success: populates `currentUser` signal with display name and authorities.
   * On 401/error: Spring Security redirects the full page to /nabeh/login at the
   * HTTP layer before Angular bootstraps. If the Angular app is served without
   * Spring Security (e.g. a dev proxy or CDN), the call fails and the SPA renders
   * without a user chip — no redirect occurs, and `currentUser` stays null.
   */
  loadCurrentUser(): Observable<void> {
    return this.http.get<CurrentUser>(this.api.meUrl).pipe(
      tap(user => this.currentUser.set(user)),
      map(() => void 0),
      catchError(() => {
        // If we reach here, no server-side redirect happened (e.g. dev mode).
        // App will render without a user chip.
        return EMPTY;
      })
    );
  }

  /**
   * POST to Spring Security's logout endpoint (CSRF-protected).
   * The server responds with 302 → /nabeh/login. The fetch-based HttpClient
   * follows the redirect and returns the login HTML as text. Both success
   * and error paths redirect the browser to the login page.
   */
  logout(): void {
    this.http.post(this.api.logoutUrl, {}, { responseType: 'text' }).subscribe({
      next: () => window.location.href = this.api.loginUrl,
      error: () => window.location.href = this.api.loginUrl
    });
  }
}
```

### 5.2 `ApiService` — New URL entries

```typescript
get meUrl(): string     { return `${this.basePath}/api/me`; }
get logoutUrl(): string { return `${this.basePath}/logout`; }
get loginUrl(): string  { return `${this.basePath}/login`; }
```

### 5.3 Navbar changes

Add to `navbar.component.html` (using Angular 20 `@if` control flow, consistent with the existing codebase):

```html
    <!-- User chip (right-most slot, after the Reset button) -->
    @if (authService.currentUser(); as user) {
      <div class="divider"></div>
      <div class="user-chip">
        <i class="pi pi-user"></i>
        <span class="user-name">{{ user.displayName }}</span>
        <button type="button" class="icon-btn logout-btn"
                (click)="authService.logout()"
                title="Sign out">
          <i class="pi pi-sign-out"></i>
        </button>
      </div>
    }
```

`NavbarComponent` injects `AuthService`:
```typescript
readonly authService = inject(AuthService);
```

### 5.4 App Initializer

In `app.config.ts`, register an `APP_INITIALIZER` that calls `authService.loadCurrentUser()` before the app renders. This ensures the display name is available from the first paint.

```typescript
import { APP_INITIALIZER, ApplicationConfig, ... } from '@angular/core';
import { AuthService } from './core/services/auth.service';

export const appConfig: ApplicationConfig = {
  providers: [
    // …existing providers…
    {
      provide: APP_INITIALIZER,
      useFactory: (auth: AuthService) => () => auth.loadCurrentUser(),
      deps: [AuthService],
      multi: true
    }
  ]
};
```

> [!NOTE]
> No Angular route guard is needed. Spring Security redirects unauthenticated requests to `/nabeh/login` **at the HTTP layer**, before Angular even bootstraps. The `APP_INITIALIZER` assumption is that the browser was redirected and authenticated _before_ `index.html` was served. If the SPA is served from a dev proxy without Spring Security, `loadCurrentUser()` fails and the app renders without a user chip — this is intentional for local UI development.

### 5.5 SSE Session-Expiry Handling

The `ChatService.submitQuestion()` uses `fetch()` (not `HttpClient`) for the SSE stream. If the session expires mid-conversation, the SSE `fetch` will receive a `302` redirect to `/nabeh/login`, and `response.ok` will be `false` when the redirected HTML page is returned.

Add to the existing error handling in `chat.service.ts`:

```typescript
// After the fetch() call, before reading the stream:
if (response.redirected && response.url.includes('/login')) {
  // Session expired — redirect to login
  window.location.href = this.api.basePath + '/login';
  return;
}

if (!response.ok) {
  // Check if we got HTML back (session expired, redirected to login page)
  const contentType = response.headers.get('content-type') || '';
  if (contentType.includes('text/html')) {
    window.location.href = this.api.basePath + '/login';
    return;
  }
  // … existing error handling …
}
```

---

## 6. Configuration

### 6.1 `application.properties` changes for `nabeh-server`

```properties
# ── Remove anonymous access ──────────────────────────────────────────────────
nabeh.security.allow-anonymous=false
nabeh.report.allow-anonymous=false

# ── Local form-login users (dev / self-hosted without OIDC) ──────────────────
# Passwords use DelegatingPasswordEncoder format: {bcrypt}$2a$12$...
nabeh.security.auth.local.users[0].username=admin
nabeh.security.auth.local.users[0].password={bcrypt}$2a$12$LJ4chVg0P5v2P2ZtVKbDXeFPcbVBt73m4RFlExampleHash
nabeh.security.auth.local.users[0].roles=NABEH_ADMIN,NABEH_USER

# ── OIDC (disabled by default; enable for Keycloak / Entra / Okta) ───────────
nabeh.security.auth.oidc.enabled=false
nabeh.security.auth.oidc.username-attribute=preferred_username
nabeh.security.auth.oidc.roles-attribute=realm_access.roles

# ── Shared session (Redis, required for more than one replica) ───────────────
# nabeh.session.store=redis   (NabehRedisSessionConfig; v1.1)
# spring.data.redis.host=redis
# spring.data.redis.port=6379
```

> [!CAUTION]
> In production, **never** commit user passwords to source-controlled `application.properties`. Use environment variables (`NABEH_SECURITY_AUTH_LOCAL_USERS_0_PASSWORD`), Spring Cloud Config, or mounted Kubernetes secrets.

### 6.2 Keycloak OIDC activation (`application-keycloak.properties`)

```properties
nabeh.security.auth.oidc.enabled=true

spring.security.oauth2.client.registration.keycloak.client-id=nabeh-server
spring.security.oauth2.client.registration.keycloak.client-secret=${KEYCLOAK_CLIENT_SECRET}
spring.security.oauth2.client.registration.keycloak.scope=openid,profile,email
spring.security.oauth2.client.registration.keycloak.authorization-grant-type=authorization_code
spring.security.oauth2.client.registration.keycloak.redirect-uri={baseUrl}/login/oauth2/code/keycloak

spring.security.oauth2.client.provider.keycloak.issuer-uri=https://keycloak.example.com/realms/nabeh
```

> [!TIP]
> The same `application-keycloak.properties` pattern works for Microsoft Entra ID (provider `azure`) or Okta (provider `okta`) by changing only the `registration.*` and `provider.*` keys — no Java code changes required.

---

## 7. Session & Cookie Security

| Attribute | Value | Rationale |
|---|---|---|
| `JSESSIONID` SameSite | `Lax` | Prevents CSRF via cross-site form POST while allowing top-level navigations (OIDC redirect) |
| `JSESSIONID` HttpOnly | `true` | JavaScript cannot read the session identifier |
| `JSESSIONID` Secure | `true` (prod) | Transmitted only over HTTPS |
| Session timeout | `30 min` (configurable via `server.servlet.session.timeout`) | Balance between UX and security |
| `XSRF-TOKEN` HttpOnly | `false` | Angular reads it to set `X-XSRF-TOKEN` header on POST/PUT/DELETE |
| `XSRF-TOKEN` SameSite | `Lax` | Must be `Lax` (not `Strict`) to survive the OIDC callback redirect from the IdP — `Strict` would strip the cookie on the cross-site navigation back from Keycloak, breaking CSRF-protected requests immediately after OIDC login |

```properties
# Enforce in production
server.servlet.session.cookie.http-only=true
server.servlet.session.cookie.secure=true
server.servlet.session.cookie.same-site=lax
server.servlet.session.timeout=30m
```

---

## 8. Sequence Diagrams

### 8.1 Local Form Login

```mermaid
sequenceDiagram
    actor User
    participant Browser
    participant SpringSecurity as Spring Security
    participant NabehLogin as NabehLoginController
    participant NabehAPI as /nabeh/api/**

    User->>Browser: Navigate to /nabeh
    Browser->>SpringSecurity: GET /nabeh
    SpringSecurity-->>Browser: 302 → /nabeh/login
    Browser->>NabehLogin: GET /nabeh/login
    NabehLogin-->>Browser: 200 login.html (CSRF token in form)
    User->>Browser: Enter username + password → Submit
    Browser->>SpringSecurity: POST /nabeh/login (form + CSRF)
    SpringSecurity->>SpringSecurity: Authenticate via UserDetailsService
    SpringSecurity-->>Browser: 302 → /nabeh (Set-Cookie: JSESSIONID)
    Browser->>NabehLogin: GET /nabeh/api/me
    NabehLogin-->>Browser: 200 {displayName, authorities}
    User->>Browser: Submit question
    Browser->>NabehAPI: POST /nabeh/api/ask (Cookie: JSESSIONID + X-XSRF-TOKEN)
    NabehAPI-->>Browser: 200 QueryResult
```

### 8.2 OIDC / Keycloak Login

```mermaid
sequenceDiagram
    actor User
    participant Browser
    participant SpringSecurity as Spring Security / OAuth2 Login
    participant Keycloak

    User->>Browser: Navigate to /nabeh
    Browser->>SpringSecurity: GET /nabeh → 302 /nabeh/login
    User->>Browser: Click "Sign in with Keycloak"
    Browser->>SpringSecurity: GET /oauth2/authorization/keycloak
    SpringSecurity-->>Browser: 302 → Keycloak (Authorization Code + state)
    Browser->>Keycloak: Keycloak login page
    User->>Keycloak: Authenticate
    Keycloak-->>Browser: 302 → /login/oauth2/code/keycloak?code=...
    Browser->>SpringSecurity: GET /login/oauth2/code/keycloak?code=...
    SpringSecurity->>Keycloak: Exchange code for tokens (server-side, confidential client)
    Keycloak-->>SpringSecurity: access_token + id_token (server-side only)
    SpringSecurity->>SpringSecurity: NabehOidcRoleGranter maps claims → GrantedAuthority
    SpringSecurity-->>Browser: 302 → /nabeh (Set-Cookie: JSESSIONID)
    Note over SpringSecurity,Browser: access_token stays server-side; browser never sees it
```

### 8.3 Logout

```mermaid
sequenceDiagram
    actor User
    participant Browser
    participant Angular as Angular AuthService
    participant SpringSecurity

    User->>Browser: Click Logout button
    Angular->>SpringSecurity: POST /nabeh/logout (X-XSRF-TOKEN header, responseType: text)
    SpringSecurity->>SpringSecurity: Invalidate HttpSession, clear caches
    SpringSecurity-->>Angular: 302 → /nabeh/login (followed by fetch; returns login HTML as text)
    Angular->>Browser: window.location.href = /nabeh/login (full page reload)
```

### 8.4 SSE Session Expiry

```mermaid
sequenceDiagram
    actor User
    participant Browser
    participant Angular as Angular ChatService
    participant SpringSecurity

    User->>Angular: Submit question (session active)
    Angular->>SpringSecurity: POST /nabeh/api/ask/stream (fetch SSE)
    Note over Angular: ... time passes, session expires ...
    SpringSecurity-->>Angular: 302 → /nabeh/login (response.redirected = true)
    Angular->>Angular: Detect redirect to /login in response URL
    Angular->>Browser: window.location.href = /nabeh/login
```

---

## 9. Impact on Existing `DefaultNabehCallerResolver`

No change to the resolver itself — it already reads from `SecurityContextHolder`. The only change is in `application.properties`:

```diff
-nabeh.security.allow-anonymous=true
+nabeh.security.allow-anonymous=false
```

Because every request now has a valid `Authentication` (form login or OIDC), `SpringSecurityHelper.resolveActorId()` always returns a non-null value, and the `UnauthenticatedException` path is never reached in normal operation.

---

## 10. Maven / Build Changes

### `nabeh-server/pom.xml` — new dependencies

```xml
<!-- Spring Security (form login + OAuth2 client for OIDC) -->
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-security</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-oauth2-client</artifactId>
  <!-- Provides OIDC support; safe to include even when nabeh.security.auth.oidc.enabled=false -->
</dependency>

<!-- Thymeleaf for the login page template -->
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-thymeleaf</artifactId>
</dependency>
<!-- Use springsecurity7 for Spring Boot 4 / Spring Security 7 compatibility -->
<dependency>
  <groupId>org.thymeleaf.extras</groupId>
  <artifactId>thymeleaf-extras-springsecurity7</artifactId>
</dependency>

<!-- Spring Session Redis (clustered sessions — optional, env-gated) -->
<dependency>
  <groupId>org.springframework.session</groupId>
  <artifactId>spring-session-data-redis</artifactId>
  <optional>true</optional>
</dependency>
```

> [!WARNING]
> Before the first build, run `./mvnw -pl nabeh-server clean` to remove the stale `SecurityConfig.class` from target. See §4.0.

---

## 11. New Files Summary

| File | Module | Purpose |
|---|---|---|
| `NabehSecurityConfig.java` | `nabeh-server` | `SecurityFilterChain` — form + OIDC login, CSRF, logout, `HttpSessionEventPublisher` |
| `NabehAuthProperties.java` | `nabeh-server` | `@ConfigurationProperties(prefix="nabeh.security.auth")` |
| `NabehUserDetailsConfig.java` | `nabeh-server` | `InMemoryUserDetailsManager` + `DelegatingPasswordEncoder` for local-login mode |
| `NabehOidcRoleGranter.java` | `nabeh-server` | Maps OIDC claims → Spring `GrantedAuthority` (navigates nested claim paths) |
| `NabehLoginController.java` | `nabeh-server` | Serves `/nabeh/login` page + `/nabeh/api/me` JSON endpoint + `resolveDisplayName()` |
| `templates/nabeh/login.html` | `nabeh-server` | Thymeleaf login form (self-contained CSS, dark-mode-ready, RTL-aware) |
| `auth.service.ts` | `nabeh-spring-boot-starter` (webapp) | Angular `AuthService` — `currentUser` signal + `logout()` with 302 handling |
| Updated `api.service.ts` | `nabeh-spring-boot-starter` (webapp) | Add `meUrl`, `logoutUrl`, `loginUrl` |
| Updated `navbar.component.*` | `nabeh-spring-boot-starter` (webapp) | User chip with display name + Logout button (Angular 20 `@if`) |
| Updated `app.config.ts` | `nabeh-spring-boot-starter` (webapp) | `APP_INITIALIZER` to load current user |
| Updated `chat.service.ts` | `nabeh-spring-boot-starter` (webapp) | SSE session-expiry detection and redirect |

> [!NOTE]
> The Angular files live in `nabeh-spring-boot-starter` because the SPA is embedded there. These are presentation-only changes (display name + logout button) with no Spring dependency. See the scope exception note at the top of this document.

---

## 12. Updated Security Audit Checklist

- [ ] `nabeh.security.allow-anonymous=false`
- [ ] `nabeh.report.allow-anonymous=false`
- [ ] Stale `SecurityConfig.class` removed (`./mvnw -pl nabeh-server clean`)
- [ ] `NabehSecurityConfig` is the **only** `SecurityFilterChain` active; no conflicting bean from the old `SecurityConfig`
- [ ] `JSESSIONID` cookie is `HttpOnly=true`, `Secure=true`, `SameSite=Lax`
- [ ] `XSRF-TOKEN` cookie is `HttpOnly=false` (required for Angular interceptor), `SameSite=Lax`
- [ ] `XSRF-TOKEN` is present on the first SPA page load after login, and the raw cookie value is accepted in `X-XSRF-TOKEN` (plain `CsrfTokenRequestAttributeHandler`, not XOR)
- [ ] `/nabeh/api/me` returns only `displayName` + `authorities` — no token, no raw principal
- [ ] OIDC `access_token` and `id_token` are never serialized into the HTTP response body or cookies
- [ ] For OIDC: `client-secret` sourced from env var / vault — not committed to source control
- [ ] For OIDC: `redirect-uri` registered in the IdP matches the deployed hostname exactly
- [ ] Session timeout is ≤ 30 minutes for sensitive deployments
- [ ] `HttpSessionEventPublisher` bean is registered (required for concurrent session control)
- [ ] Spring Session Redis is used in clustered / multi-instance deployments (prevents session affinity requirement)
- [ ] Actuator health endpoint is restricted (`management.endpoint.health.show-details=when-authorized`)
- [ ] Login page (`/nabeh/login`) is accessible without authentication (`permitAll()`); everything else requires a role
- [ ] Logout is `POST`-only and CSRF-protected; `GET /nabeh/logout` is not wired
- [ ] Local-login users are **never** defined in source-controlled `application.properties` in production — use env vars, Spring Cloud Config, or mounted secrets
- [ ] Passwords in config use `DelegatingPasswordEncoder` format (`{bcrypt}$2a$12$...`)

---

## 13. Migration Path for Existing Deployments

1. **Local demo (`nabeh-demo`)**: The demo module has its own `application.properties` with `nabeh.security.allow-anonymous=true`. **Keep it anonymous** — the demo is for showcasing the text-to-SQL pipeline, not auth. No changes needed to `nabeh-demo`.
2. **`nabeh-server` standalone**: Set `nabeh.security.allow-anonymous=false`, add a local user under `nabeh.security.auth.local.users`, and run `./mvnw -pl nabeh-server clean package`.
3. **Docker Compose**: Set `NABEH_SECURITY_ALLOW_ANONYMOUS=false` in `.env`; mount the user config or point to Keycloak via the profile.
4. **Keycloak / Enterprise**: Activate the `keycloak` profile (`--spring.profiles.active=keycloak`), populate `KEYCLOAK_CLIENT_SECRET` in the environment, and create the `nabeh-server` client in Keycloak with the `NABEH_USER` realm role.
5. **Other OIDC providers** (Entra, Okta): Copy `application-keycloak.properties`, rename the registration key, and update `issuer-uri`. Zero Java changes required.
