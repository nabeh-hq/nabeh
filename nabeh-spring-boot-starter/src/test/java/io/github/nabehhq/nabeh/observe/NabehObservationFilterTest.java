package io.github.nabehhq.nabeh.observe;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.Observation.Context;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class NabehObservationFilterTest {

    @Test
    void meterFilterDeniesObservationNamesAndKeepsDerivedMeters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.config().meterFilter(new NabehObservationMeterFilter());

        registry.counter("nabeh.ask").increment();
        registry.counter("nabeh.stage").increment();
        registry.counter("nabeh.mcp").increment();
        registry.counter("nabeh.report").increment();
        registry.counter("nabeh.schedule").increment();
        registry.counter("nabeh.notification").increment();
        registry.counter("nabeh.asks").increment();
        registry.timer("nabeh.stage.generate");
        registry.timer("nabeh.stage.explain");
        registry.counter("nabeh.mcp.calls").increment();
        registry.timer("nabeh.schedule.tick");
        registry.counter("nabeh.notification.enqueued").increment();

        assertThat(registry.getMeters().stream().map(meter -> meter.getId().getName())).containsExactlyInAnyOrder(
                "nabeh.asks", "nabeh.stage.generate", "nabeh.stage.explain", "nabeh.mcp.calls", "nabeh.schedule.tick",
                "nabeh.notification.enqueued");
    }

    @Test
    void filterOmitsStatementsWhenTheSwitchIsOff() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationFilter(new NabehObservationFilter(false));
        Observation observation = Observation.createNotStarted("nabeh.ask", registry)
                .highCardinalityKeyValue("nabeh.question", "how many").highCardinalityKeyValue("nabeh.sql", "SELECT 1");
        observation.observe(() -> {
        });
        Context ctx = observation.getContext();
        assertThat(ctx.getHighCardinalityKeyValue("nabeh.question")).isNull();
        assertThat(ctx.getHighCardinalityKeyValue("nabeh.sql")).isNull();
    }

    @Test
    void jdbcObservationKeepsNoKeys() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationFilter(new NabehObservationFilter(true));
        Observation observation = Observation.createNotStarted("jdbc.query", registry)
                .highCardinalityKeyValue("spring.jdbc.query", "SELECT password")
                .lowCardinalityKeyValue("outcome", "ok");
        observation.observe(() -> {
        });
        Context ctx = observation.getContext();
        assertThat(ctx.getHighCardinalityKeyValues()).isEmpty();
        assertThat(ctx.getLowCardinalityKeyValues()).isEmpty();
    }

    @Test
    void textRedactionMasksLiteralsWithoutTreatingAnExplainWarningAsSql() {
        String warning = NabehTextRedaction
                .redactLogText("EXPLAIN inspection failed or unsupported: Duplicate entry 'sentinel-literal'", false);
        assertThat(warning).doesNotContain("sentinel-literal").contains("?").isNotEqualTo(NabehTextRedaction.REDACTED);

        assertThat(NabehTextRedaction.redactLogText("SELECT id FROM orders WHERE city = 'Cairo'", false))
                .isEqualTo(NabehTextRedaction.REDACTED);
        assertThat(NabehTextRedaction.redactLogText("SELECT id FROM orders", true)).startsWith("SELECT id");
    }
}
