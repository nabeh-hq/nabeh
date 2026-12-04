package io.github.nabehhq.nabeh.server.controller;

import java.util.List;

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

import io.github.nabehhq.nabeh.server.config.NabehAuthProperties;

/**
 * Serves the login page and the identity endpoint the embedded Angular UI calls on startup.
 * <p>
 * {@code /api/me} deliberately returns only a display name and authorities: never the session id, the OIDC access
 * token, or the raw principal.
 */
@Controller
@RequestMapping("${nabeh.web.path:/nabeh}")
public class NabehLoginController {

    private final NabehAuthProperties authProps;

    public NabehLoginController(NabehAuthProperties authProps) {
        this.authProps = authProps;
    }

    /** {@code GET /nabeh/login} — render the login form. */
    @GetMapping("/login")
    public String loginPage(Model model) {
        model.addAttribute("oidcEnabled", authProps.getOidc().isEnabled());
        return "nabeh/login";
    }

    /** {@code GET /nabeh/login-error} — same form, with the error flag set. */
    @GetMapping("/login-error")
    public String loginError(Model model) {
        model.addAttribute("loginError", true);
        model.addAttribute("oidcEnabled", authProps.getOidc().isEnabled());
        return "nabeh/login";
    }

    /** {@code GET /nabeh/api/me} — display name + authorities of the current session. */
    @GetMapping("/api/me")
    @ResponseBody
    public ResponseEntity<MeResponse> me(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(new MeResponse(resolveDisplayName(authentication),
                authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList()));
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

    public record MeResponse(String displayName, List<String> authorities) {
    }
}
