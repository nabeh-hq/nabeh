package io.github.nabehhq.nabeh.mcp;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.NabehException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpRateLimiterTest {

    @Test
    void disabledByDefault() {
        McpRateLimiter limiter = new McpRateLimiter(new NabehMcpProperties());

        try (McpRateLimiter.Permit ignored = limiter.acquire("actor")) {
            assertThat(ignored).isSameAs(McpRateLimiter.Permit.NOOP);
        }
    }

    @Test
    void exhaustsThePerCallerTokenBucket() {
        NabehMcpProperties properties = new NabehMcpProperties();
        properties.getRateLimit().setEnabled(true);
        properties.getRateLimit().setRequestsPerMinute(1);
        McpRateLimiter limiter = new McpRateLimiter(properties);

        try (McpRateLimiter.Permit ignored = limiter.acquire("actor")) {
            assertThat(ignored).isNotSameAs(McpRateLimiter.Permit.NOOP);
        }

        assertThatThrownBy(() -> limiter.acquire("actor")).isInstanceOf(NabehException.class)
                .hasFieldOrPropertyWithValue("errorCode", "RATE_LIMITED")
                .satisfies(ex -> assertThat(((NabehException) ex).getDetails()).containsEntry("retryAfterSeconds", 60L)
                        .containsEntry("requestsPerMinute", 1));
    }

    @Test
    void rejectsMoreThanThePerCallerInFlightCap() {
        NabehMcpProperties properties = new NabehMcpProperties();
        properties.getRateLimit().setEnabled(true);
        properties.getRateLimit().setRequestsPerMinute(60);
        properties.getRateLimit().setConcurrentPerCaller(1);
        McpRateLimiter limiter = new McpRateLimiter(properties);

        try (McpRateLimiter.Permit ignored = limiter.acquire("actor")) {
            assertThatThrownBy(() -> limiter.acquire("actor")).isInstanceOf(NabehException.class)
                    .hasFieldOrPropertyWithValue("errorCode", "RATE_LIMITED")
                    .satisfies(ex -> assertThat(((NabehException) ex).getDetails())
                            .containsEntry("concurrentPerCaller", 1).containsEntry("retryAfterSeconds", 1L));
        }
    }
}
