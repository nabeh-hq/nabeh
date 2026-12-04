package io.github.nabehhq.nabeh.observe;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationRegistry;

/**
 * Observation filter and the exact-name meter deny. Present whether or not a tracing bridge is on the classpath.
 */
@AutoConfiguration
@ConditionalOnClass(ObservationRegistry.class)
public class NabehObservationAutoConfiguration {

    @Bean
    public ObservationFilter nabehObservationFilter(Environment environment) {
        boolean include = environment.getProperty("nabeh.otel.include-statement", Boolean.class, false);
        return new NabehObservationFilter(include);
    }

    @Bean
    @ConditionalOnClass(MeterFilter.class)
    public MeterFilter nabehObservationMeterFilter() {
        return new NabehObservationMeterFilter();
    }

    @Bean
    @ConditionalOnClass(MeterRegistry.class)
    public MeterBinder nabehStageMeters() {
        return new NabehStageMeters();
    }
}
