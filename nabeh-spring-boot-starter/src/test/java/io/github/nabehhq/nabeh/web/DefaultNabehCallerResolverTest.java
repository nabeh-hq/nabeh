package io.github.nabehhq.nabeh.web;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import jakarta.servlet.http.HttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class DefaultNabehCallerResolverTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void returnsHostScopeWhenRequestIsNull() {
        DefaultNabehCallerResolver resolver = new DefaultNabehCallerResolver(true);
        CallerScope scope = resolver.resolveCaller(null);
        assertThat(scope).isEqualTo(CallerScope.HOST);
    }

    @Test
    void returnsAnonymousWhenNoSecurityContextAndAllowed() {
        DefaultNabehCallerResolver resolver = new DefaultNabehCallerResolver(true);
        HttpServletRequest request = mock(HttpServletRequest.class);
        CallerScope scope = resolver.resolveCaller(request);
        assertThat(scope).isEqualTo(CallerScope.ANONYMOUS);
    }

    @Test
    void throwsUnauthenticatedWhenNoSecurityContextAndNotAllowed() {
        DefaultNabehCallerResolver resolver = new DefaultNabehCallerResolver(false);
        HttpServletRequest request = mock(HttpServletRequest.class);
        assertThatThrownBy(() -> resolver.resolveCaller(request)).isInstanceOf(UnauthenticatedException.class)
                .hasMessageContaining("Authentication required");
    }

    @Test
    void returnsAuthenticatedActorScopeEvenWhenAnonymousDisabled() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("alice", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        DefaultNabehCallerResolver resolver = new DefaultNabehCallerResolver(false);
        HttpServletRequest request = mock(HttpServletRequest.class);

        CallerScope scope = resolver.resolveCaller(request);
        assertThat(scope).isEqualTo(new CallerScope("alice", null));
    }

    @Test
    void treatsAnonymousAuthenticationTokenAsUnauthenticated() {
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("key", "anon", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        HttpServletRequest request = mock(HttpServletRequest.class);

        assertThat(new DefaultNabehCallerResolver(true).resolveCaller(request)).isEqualTo(CallerScope.ANONYMOUS);
        assertThatThrownBy(() -> new DefaultNabehCallerResolver(false).resolveCaller(request))
                .isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    void treatsAnonymousUserLiteralNameAsUnauthenticated() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("anonymousUser",
                "pw", List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        HttpServletRequest request = mock(HttpServletRequest.class);

        assertThat(new DefaultNabehCallerResolver(true).resolveCaller(request)).isEqualTo(CallerScope.ANONYMOUS);
        assertThatThrownBy(() -> new DefaultNabehCallerResolver(false).resolveCaller(request))
                .isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    void treatsUnauthenticatedTokenAsUnauthenticated() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("bob", "pw"));
        HttpServletRequest request = mock(HttpServletRequest.class);

        assertThat(new DefaultNabehCallerResolver(true).resolveCaller(request)).isEqualTo(CallerScope.ANONYMOUS);
        assertThatThrownBy(() -> new DefaultNabehCallerResolver(false).resolveCaller(request))
                .isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    void treatsBlankPrincipalNameAsUnauthenticated() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("   ", "pw", List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        HttpServletRequest request = mock(HttpServletRequest.class);

        assertThat(new DefaultNabehCallerResolver(true).resolveCaller(request)).isEqualTo(CallerScope.ANONYMOUS);
        assertThatThrownBy(() -> new DefaultNabehCallerResolver(false).resolveCaller(request))
                .isInstanceOf(UnauthenticatedException.class);
    }
}
