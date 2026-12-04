package io.github.nabehhq.nabeh.mcp;

import java.util.List;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.nabehhq.nabeh.api.NabehException;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpringSecurityMcpToolAuthorizerTest {

    private final NabehMcpProperties properties = new NabehMcpProperties();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void disabledAuthorizerAllowsEverything() {
        assertThatCode(() -> authorizer().require("NABEH_MCP_SQL")).doesNotThrowAnyException();
    }

    @Test
    void enabledAuthorizerRejectsAnonymousCallers() {
        properties.getSecurity().setEnabled(true);

        assertThatThrownBy(() -> authorizer().require("NABEH_MCP_SQL")).isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    void enabledAuthorizerRejectsAMissingAuthority() {
        properties.getSecurity().setEnabled(true);
        authenticate("NABEH_MCP_ASK");

        assertThatThrownBy(() -> authorizer().require("NABEH_MCP_SQL")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "FORBIDDEN")
                .satisfies(ex -> Assertions.assertThat(((NabehException) ex).getDetails())
                        .containsEntry("requiredAuthority", "NABEH_MCP_SQL"));
    }

    @Test
    void enabledAuthorizerAcceptsTheConfiguredAuthority() {
        properties.getSecurity().setEnabled(true);
        authenticate("NABEH_MCP_SQL");

        assertThatCode(() -> authorizer().require("NABEH_MCP_SQL")).doesNotThrowAnyException();
    }

    @Test
    void enabledAuthorizerAcceptsTheRolePrefixedForm() {
        properties.getSecurity().setEnabled(true);
        authenticate("ROLE_NABEH_MCP_SQL");

        assertThatCode(() -> authorizer().require("NABEH_MCP_SQL")).doesNotThrowAnyException();
    }

    private SpringSecurityMcpToolAuthorizer authorizer() {
        return new SpringSecurityMcpToolAuthorizer(properties);
    }

    private static void authenticate(String authority) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("agent", "n/a",
                List.of(new SimpleGrantedAuthority(authority))));
    }
}
