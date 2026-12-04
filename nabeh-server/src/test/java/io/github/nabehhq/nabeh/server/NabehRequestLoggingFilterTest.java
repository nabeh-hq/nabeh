package io.github.nabehhq.nabeh.server;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.server.filter.NabehRequestLoggingFilter;

import static org.assertj.core.api.Assertions.assertThat;

class NabehRequestLoggingFilterTest {

    @Test
    void skipsActuatorAndStaticAssetsAndKeepsApiCalls() {
        assertThat(NabehRequestLoggingFilter.skip("/actuator/health")).isTrue();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/actuator/health/liveness")).isTrue();
        assertThat(NabehRequestLoggingFilter.skip("/favicon.ico")).isTrue();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/main.abc123.js")).isTrue();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/styles.css")).isTrue();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/index.html")).isTrue();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/media/logo.svg")).isTrue();

        assertThat(NabehRequestLoggingFilter.skip("/nabeh")).isFalse();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/")).isFalse();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/api/ask")).isFalse();
        assertThat(NabehRequestLoggingFilter.skip("/nabeh/login")).isFalse();
        assertThat(NabehRequestLoggingFilter.skip("/mcp")).isFalse();
    }
}
