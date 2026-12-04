package io.github.nabehhq.nabeh.mcp;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import io.github.nabehhq.nabeh.web.DefaultNabehCallerResolver;
import io.modelcontextprotocol.common.McpTransportContext;
import jakarta.servlet.http.HttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class McpCallerResolverTest {

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void stdioWithoutRequest_isHost() {
        McpCallerResolver resolver = new McpCallerResolver(new DefaultNabehCallerResolver(false), true);

        assertThat(resolver.resolve(null)).isEqualTo(CallerScope.HOST);
    }

    @Test
    void httpWithoutRequest_isRejected() {
        McpCallerResolver resolver = new McpCallerResolver(new DefaultNabehCallerResolver(false), false);

        assertThatThrownBy(() -> resolver.resolve(null)).isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    void httpRequest_usesTheWebResolver() {
        HttpServletRequest request = new MockHttpServletRequest();
        McpSyncRequestContext context = mock(McpSyncRequestContext.class);
        when(context.transportContext())
                .thenReturn(McpTransportContext.create(Map.of(NabehMcpHttp.REQUEST_KEY, request)));
        McpCallerResolver resolver = new McpCallerResolver(new DefaultNabehCallerResolver(true), true);

        assertThat(resolver.resolve(context)).isEqualTo(CallerScope.ANONYMOUS);
    }

    @Test
    void httpRequestOnTheHolder_isNotHost() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        McpCallerResolver resolver = new McpCallerResolver(new DefaultNabehCallerResolver(false), false);

        assertThatThrownBy(() -> resolver.resolve(null)).isInstanceOf(UnauthenticatedException.class);
    }
}
