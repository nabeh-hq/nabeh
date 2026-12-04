package io.github.nabehhq.nabeh.api;

import java.util.Locale;

/**
 * How a schedule fires. {@link #ONCE} runs at one absolute instant and then turns off. {@link #RECURRING} repeats on a
 * five-field cron.
 */
public enum ScheduleKind {
    ONCE, RECURRING;

    public static ScheduleKind fromId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Schedule kind is required");
        }
        try {
            return valueOf(id.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown schedule kind: " + id);
        }
    }
}
