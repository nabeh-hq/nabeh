package io.github.nabehhq.nabeh.observe;

import io.github.nabehhq.nabeh.api.Stage;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * Registers each {@code nabeh.stage.*} timer before the first ask.
 * <p>
 * OpenObserve charts a timer's {@code _count} series with PromQL {@code rate()} and {@code increase()}. A timer created
 * on the first recording is exported already at 1, and a process that runs that stage once never changes the value, so
 * both functions stay 0 and the explorer draws an empty chart. A timer that already exists at 0 makes that first
 * recording an increase the chart can see.
 */
public final class NabehStageMeters implements MeterBinder {

    @Override
    public void bindTo(MeterRegistry registry) {
        for (Stage stage : Stage.values()) {
            Timer.builder("nabeh.stage." + stage.name().toLowerCase()).register(registry);
        }
    }
}
