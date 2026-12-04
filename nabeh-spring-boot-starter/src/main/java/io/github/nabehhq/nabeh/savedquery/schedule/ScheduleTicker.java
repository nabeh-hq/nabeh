package io.github.nabehhq.nabeh.savedquery.schedule;

import java.time.Instant;
import java.util.Objects;

/** One daemon thread's worth of schedule claims. Not a Spring {@code @Scheduled} method. */
public final class ScheduleTicker {

    private final ScheduleService schedules;

    public ScheduleTicker(ScheduleService schedules) {
        this.schedules = Objects.requireNonNull(schedules);
    }

    public void tick() {
        schedules.tick(Instant.now());
    }
}
