package io.github.nabehhq.nabeh.mcp;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.nabehhq.nabeh.api.QueryCancellation;

import static org.assertj.core.api.Assertions.assertThat;

class McpRequestCancellationTest {

    @Test
    void nullRequestUsesNoop() {
        assertThat(McpRequestCancellation.forRequest(null)).isSameAs(QueryCancellation.noop());
    }

    @Test
    void nonAsyncRequestUsesNoop() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThat(McpRequestCancellation.forRequest(request)).isSameAs(QueryCancellation.noop());
    }

    @Test
    void asyncCompletionFlipsTheToken() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAsyncSupported(true);
        request.startAsync();

        QueryCancellation cancellation = McpRequestCancellation.forRequest(request);
        assertThat(cancellation.isCancelled()).isFalse();

        request.getAsyncContext().complete();

        assertThat(cancellation.isCancelled()).isTrue();
    }
}
