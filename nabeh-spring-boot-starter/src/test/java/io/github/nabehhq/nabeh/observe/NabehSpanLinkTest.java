package io.github.nabehhq.nabeh.observe;

import org.junit.jupiter.api.Test;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class NabehSpanLinkTest {

    @Test
    void captureWithoutATraceContextReturnsNull() {
        ObservationRegistry registry = ObservationRegistry.create();
        Observation.createNotStarted("nabeh.ask", registry).observe(() -> {
            assertThat(NabehSpanLink.capture(registry)).isNull();
        });
        assertThat(NabehSpanLink.capture(registry)).isNull();
    }

    @Test
    void onlyW3cIdsAreValid() {
        assertThat(NabehSpanLink.valid("1a2b3c4d", "1a2b3c4d")).isFalse();
        assertThat(NabehSpanLink.valid("0".repeat(32), "0".repeat(16))).isFalse();
        assertThat(NabehSpanLink.valid("0123456789abcdef0123456789abcdef", "0123456789abcdef")).isTrue();
    }
}
