package io.github.nabehhq.nabeh.observe;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.config.MeterFilterReply;

/**
 * Drops the five observation meter names by exact match. {@code nabeh.asks}, {@code nabeh.stage.*},
 * {@code nabeh.mcp.*}, and {@code nabeh.schedule.*} stay, because this is not a prefix rule.
 */
public final class NabehObservationMeterFilter implements MeterFilter {

    @Override
    public MeterFilterReply accept(Meter.Id id) {
        if (NabehObservationKeys.OBSERVATION_METERS.contains(id.getName())) {
            return MeterFilterReply.DENY;
        }
        return MeterFilterReply.NEUTRAL;
    }
}
