package io.github.nabehhq.nabeh.server.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.core.i18n.LocaleDefinition;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.i18n.CallerLocaleResolver;
import io.github.nabehhq.nabeh.i18n.MessageCatalog;
import io.github.nabehhq.nabeh.server.config.NabehAuthProperties;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Serves the localized login page and the identity endpoint the embedded Angular UI calls on startup.
 * <p>
 * {@code /api/me} deliberately returns only a display name, authorities, and optional validated
 * {@code preferredLocale}: never the session id, the OIDC access token, or the raw principal.
 */
@Controller
@RequestMapping("${nabeh.web.path:/nabeh}")
public class NabehLoginController {

    private final NabehAuthProperties authProps;
    private final LocaleRegistry localeRegistry;
    private final MessageCatalog messageCatalog;
    private final CallerLocaleResolver callerLocaleResolver;
    private final String normalizedWebPath;

    public NabehLoginController(NabehAuthProperties authProps, LocaleRegistry localeRegistry,
            MessageCatalog messageCatalog, CallerLocaleResolver callerLocaleResolver,
            @Value("${nabeh.web.path:/nabeh}") String webPath) {
        this.authProps = authProps;
        this.localeRegistry = localeRegistry;
        this.messageCatalog = messageCatalog;
        this.callerLocaleResolver = callerLocaleResolver;
        this.normalizedWebPath = LoginLocaleInterceptor.normalizeWebPath(webPath);
    }

    /** {@code GET /nabeh/login} — render the login form. */
    @GetMapping("/login")
    public String loginPage(HttpServletRequest request, Model model) {
        populateLoginModel(request, model, false);
        return "nabeh/login";
    }

    /** {@code GET /nabeh/login-error} — same form, with the error flag set. */
    @GetMapping("/login-error")
    public String loginError(HttpServletRequest request, Model model) {
        populateLoginModel(request, model, true);
        return "nabeh/login";
    }

    /** {@code GET /nabeh/api/me} — display name, authorities, and optional preferredLocale of the current session. */
    @GetMapping("/api/me")
    @ResponseBody
    public ResponseEntity<MeResponse> me(Authentication authentication, HttpServletRequest request) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String displayName = resolveDisplayName(authentication);
        String preferredLocale = callerLocaleResolver.resolveLocale(request, new CallerScope(displayName)).orElse(null);
        return ResponseEntity.ok(new MeResponse(displayName,
                authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList(),
                preferredLocale));
    }

    private void populateLoginModel(HttpServletRequest request, Model model, boolean loginError) {
        Object attr = request.getAttribute(LoginLocaleInterceptor.LOCALE_ATTRIBUTE);
        LocaleDefinition locale = localeRegistry.resolve(attr instanceof String s ? s : null);
        String tag = locale.tag();

        Map<String, String> login = new LinkedHashMap<>();
        login.put("title", messageCatalog.format(tag, "auth.login.title"));
        login.put("heading", messageCatalog.format(tag, "auth.login.heading"));
        login.put("invalidCredentials", messageCatalog.format(tag, "auth.login.invalidCredentials"));
        login.put("username", messageCatalog.format(tag, "auth.login.username"));
        login.put("password", messageCatalog.format(tag, "auth.login.password"));
        login.put("submit", messageCatalog.format(tag, "auth.login.submit"));
        login.put("or", messageCatalog.format(tag, "auth.login.or"));
        login.put("oidcSignIn", messageCatalog.format(tag, "auth.login.oidcSignIn"));

        model.addAttribute("loginError", loginError);
        model.addAttribute("oidcEnabled", authProps.getOidc().isEnabled());
        model.addAttribute("login", login);
        model.addAttribute("lang", tag);
        model.addAttribute("dir", locale.direction().wireValue());
        model.addAttribute("locales", localeRegistry.enabledLocales());
        model.addAttribute("loginActionPath", normalizedWebPath + "/login");
        model.addAttribute("switcherPath",
                loginError ? normalizedWebPath + "/login-error" : normalizedWebPath + "/login");
    }

    /**
     * Human-readable name for the navbar.
     * <p>
     * OIDC: the configured username claim (e.g. {@code preferred_username}), then the full name, then the email, then
     * the subject. Local form login: the authenticated username.
     */
    private String resolveDisplayName(Authentication authentication) {
        if (authentication.getPrincipal() instanceof OidcUser oidcUser) {
            String name = oidcUser.getAttribute(authProps.getOidc().getUsernameAttribute());
            if (name != null && !name.isBlank()) {
                return name;
            }
            String fullName = oidcUser.getFullName();
            if (fullName != null && !fullName.isBlank()) {
                return fullName;
            }
            String email = oidcUser.getEmail();
            if (email != null && !email.isBlank()) {
                return email;
            }
            return oidcUser.getSubject();
        }
        return authentication.getName();
    }

    public record MeResponse(String displayName, List<String> authorities, @Nullable String preferredLocale) {
    }
}
