package io.github.nabehhq.nabeh.observe;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.Stage;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class NabehStageMetersTest {

    @Test
    void stageTimersExistAtZeroSoTheFirstRecordingIsAnIncrease() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new NabehStageMeters().bindTo(registry);

        for (Stage stage : Stage.values()) {
            Timer timer = registry.get("nabeh.stage." + stage.name().toLowerCase()).timer();
            assertThat(timer.count()).isZero();
        }

        Timer execute = registry.get("nabeh.stage.execute").timer();
        execute.record(Duration.ofMillis(40));
        assertThat(execute.count()).isEqualTo(1);
        assertThat(registry.get("nabeh.stage.execute").timers()).hasSize(1);
    }
}
