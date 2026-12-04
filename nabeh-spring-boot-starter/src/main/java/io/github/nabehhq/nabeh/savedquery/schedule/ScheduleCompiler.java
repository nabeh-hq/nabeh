package io.github.nabehhq.nabeh.savedquery.schedule;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.support.CronExpression;

import io.github.nabehhq.nabeh.api.NabehException;

/**
 * Turns a preset or a five-field cron into the expression the ticker stores. Free of JDBC and of
 * {@code SavedQueryService}: the gap rule and the summary are the same function the preview endpoint and the dialog
 * chip use.
 */
public final class ScheduleCompiler {

    private static final List<String> WEEK = List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN");
    private static final int GAP_SAMPLES = 48;

    public ScheduleCompiler() {
    }

    /**
     * @param timezone
     *            IANA id; required
     * @param preset
     *            {@code DAILY}, {@code WEEKDAYS}, {@code WEEKLY}, or {@code MONTHLY}; ignored when {@code cron} is
     *            non-blank
     * @param time
     *            {@code HH:mm}, 24-hour, zero-padded; ignored in advanced mode
     * @param daysOfWeek
     *            weekly preset days; ignored in advanced mode
     * @param dayOfMonth
     *            monthly preset day, 1..28; ignored in advanced mode
     * @param cron
     *            five-field cron; when non-blank this is advanced mode
     */
    public record Input(@Nullable String timezone, @Nullable String preset, @Nullable String time,
            @Nullable List<String> daysOfWeek, @Nullable Integer dayOfMonth, @Nullable String cron) {
    }

    /**
     * @param cron
     *            five-field expression that will be stored
     * @param timezone
     *            {@code ZoneId.getId()} of the accepted zone
     * @param summary
     *            English sentence shared with the card chip
     * @param nextFireAt
     *            next occurrence after {@code now}, in UTC
     */
    public record Compiled(String cron, String timezone, String summary, Instant nextFireAt) {
    }

    public Compiled compile(Input input, Duration minInterval, Instant now) {
        String five = fiveField(input);
        ZoneId zone = zone(input.timezone());
        CronExpression expression = parseOrReject(five);
        List<ZonedDateTime> occurrences = nextOccurrences(expression, now.atZone(zone));
        if (occurrences.size() < 2) {
            throw invalid("This cron expression never fires");
        }
        for (int i = 1; i < occurrences.size(); i++) {
            Duration gap = Duration.between(occurrences.get(i - 1), occurrences.get(i));
            if (gap.compareTo(minInterval) < 0) {
                throw invalid(gapMessage(minInterval));
            }
        }
        return new Compiled(five, zone.getId(), summarize(five), occurrences.get(0).toInstant());
    }

    /**
     * Parses a stored five-field cron. Null when it no longer parses, so a corrupt row can be paused instead of staying
     * due forever.
     */
    public static @Nullable CronExpression tryParse(@Nullable String fiveField) {
        if (fiveField == null || fiveField.isBlank()) {
            return null;
        }
        try {
            return CronExpression.parse("0 " + fiveField.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** English chip text for a five-field cron. Never throws. */
    public static String summarize(@Nullable String fiveField) {
        if (fiveField == null || fiveField.isBlank()) {
            return "Scheduled";
        }
        String trimmed = fiveField.trim();
        String[] parts = trimmed.split("\\s+");
        if (parts.length != 5) {
            return "Cron " + trimmed;
        }
        String minute = parts[0];
        String hour = parts[1];
        String dayOfMonth = parts[2];
        String month = parts[3];
        String dayOfWeek = parts[4];
        if (!"*".equals(month) || !minute.matches("\\d{1,2}") || !hour.matches("\\d{1,2}")) {
            return "Cron " + trimmed;
        }
        int hourValue = Integer.parseInt(hour);
        int minuteValue = Integer.parseInt(minute);
        if (hourValue > 23 || minuteValue > 59) {
            return "Cron " + trimmed;
        }
        String time = String.format("%02d:%02d", hourValue, minuteValue);
        if ("*".equals(dayOfMonth) && ("*".equals(dayOfWeek) || "?".equals(dayOfWeek))) {
            return "Every day at " + time;
        }
        if ("*".equals(dayOfMonth) && "MON-FRI".equalsIgnoreCase(dayOfWeek)) {
            return "Weekdays at " + time;
        }
        if ("*".equals(dayOfMonth) && dayOfWeek.matches("(?i)[A-Z]{3}(,[A-Z]{3})*")) {
            String[] days = dayOfWeek.split(",");
            List<String> labels = new ArrayList<>(days.length);
            for (String day : days) {
                labels.add(dayLabel(day));
            }
            return "Weekly on " + String.join(", ", labels) + " at " + time;
        }
        if ("*".equals(dayOfWeek) && dayOfMonth.matches("\\d{1,2}")) {
            return "Monthly on day " + Integer.parseInt(dayOfMonth) + " at " + time;
        }
        return "Cron " + trimmed;
    }

    /**
     * Idempotency key for one claimed slot. The instant is the claimed {@code next_fire_at} truncated to seconds,
     * ISO-8601 in UTC.
     */
    public static String onceSummary(Instant runAt, String timezone) {
        return "Once at " + ONCE_SUMMARY.format(runAt.atZone(zone(timezone)));
    }

    public static String slotKey(String scheduleId, Instant slot) {
        String stamp = DateTimeFormatter.ISO_INSTANT.format(slot.truncatedTo(ChronoUnit.SECONDS));
        return "sched:" + scheduleId + ":" + stamp;
    }

    /**
     * One absolute fire. {@code localDateTime} is a wall time with no offset, interpreted in {@code timezone}. The
     * instant must be strictly after {@code now}.
     */
    public Once compileOnce(@Nullable String timezone, @Nullable String localDateTime, Instant now) {
        ZoneId zone = zone(timezone);
        if (localDateTime == null || localDateTime.isBlank()) {
            throw invalid("Pick a date and time");
        }
        String text = localDateTime.trim();
        if (text.endsWith("Z") || text.contains("+") || text.lastIndexOf('-') > 7) {
            throw invalid("Send the time in the schedule timezone, without an offset");
        }
        LocalDateTime local;
        try {
            local = LocalDateTime.parse(text, ONCE_LOCAL);
        } catch (RuntimeException e) {
            throw invalid("Pick a date and time");
        }
        Instant instant = local.atZone(zone).toInstant();
        if (!instant.isAfter(now)) {
            throw invalid("Pick a time in the future");
        }
        String summary = "Once at " + ONCE_SUMMARY.format(local);
        return new Once(instant, zone.getId(), summary);
    }

    public record Once(Instant runAt, String timezone, String summary) {
    }

    private static final DateTimeFormatter ONCE_LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm[:ss]");
    private static final DateTimeFormatter ONCE_SUMMARY = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm",
            Locale.ENGLISH);

    private static String fiveField(Input input) {
        String cron = input.cron() == null ? "" : input.cron().trim();
        if (!cron.isEmpty()) {
            if (cron.length() > 64) {
                throw invalid("Cron expression is longer than 64 characters");
            }
            String[] fields = cron.split("\\s+");
            if (fields.length == 6) {
                throw invalid("Cron must be five fields (minute hour day month weekday); seconds are not accepted");
            }
            if (fields.length != 5) {
                throw invalid("Cron must be five fields: minute hour day-of-month month day-of-week");
            }
            return String.join(" ", fields);
        }
        String preset = input.preset() == null ? "" : input.preset().trim().toUpperCase(Locale.ROOT);
        if (preset.isEmpty()) {
            throw invalid("Choose a frequency or a cron expression");
        }
        int[] clock = clock(input.time());
        String minute = Integer.toString(clock[1]);
        String hour = Integer.toString(clock[0]);
        return switch (preset) {
            case "DAILY" -> minute + " " + hour + " * * *";
            case "WEEKDAYS" -> minute + " " + hour + " * * MON-FRI";
            case "WEEKLY" -> minute + " " + hour + " * * " + weekDays(input.daysOfWeek());
            case "MONTHLY" -> minute + " " + hour + " " + dayOfMonth(input.dayOfMonth()) + " * *";
            default -> throw invalid("Unknown schedule preset");
        };
    }

    private static int[] clock(@Nullable String time) {
        if (time == null || !time.matches("\\d{2}:\\d{2}")) {
            throw invalid("Time must be HH:mm in 24-hour form");
        }
        int hour = Integer.parseInt(time.substring(0, 2));
        int minute = Integer.parseInt(time.substring(3, 5));
        if (hour > 23 || minute > 59) {
            throw invalid("Time must be HH:mm in 24-hour form");
        }
        return new int[] { hour, minute };
    }

    private static String weekDays(@Nullable List<String> days) {
        if (days == null || days.isEmpty()) {
            throw invalid("Choose at least one weekday");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String day : days) {
            if (day == null) {
                throw invalid("Choose at least one weekday");
            }
            String token = day.trim().toUpperCase(Locale.ROOT);
            if (!WEEK.contains(token)) {
                throw invalid("Weekday must be one of MON, TUE, WED, THU, FRI, SAT, SUN");
            }
            if (!seen.add(token)) {
                throw invalid("Weekday " + token + " is listed more than once");
            }
        }
        List<String> ordered = new ArrayList<>();
        for (String day : WEEK) {
            if (seen.contains(day)) {
                ordered.add(day);
            }
        }
        return String.join(",", ordered);
    }

    private static int dayOfMonth(@Nullable Integer day) {
        if (day == null || day < 1 || day > 28) {
            throw invalid("Monthly schedules only support days 1 through 28");
        }
        return day;
    }

    /**
     * Accepts IANA ids. Abbreviations ({@code EST}), offsets ({@code Z}, {@code +02:00}), and zones whose normalized
     * form is an offset ({@code GMT}, {@code Etc/GMT+2}) are rejected, except the id {@code UTC}. Java does not rewrite
     * links, so {@code US/Eastern} is stored as {@code US/Eastern}.
     */
    public static ZoneId zone(@Nullable String timezone) {
        String trimmed = timezone == null ? "" : timezone.trim();
        if (trimmed.isEmpty()) {
            throw new NabehException("INVALID_TIMEZONE", "Timezone is required");
        }
        ZoneId parsed;
        try {
            parsed = ZoneId.of(trimmed);
        } catch (RuntimeException e) {
            throw new NabehException("INVALID_TIMEZONE", "Not a supported IANA timezone: " + trimmed);
        }
        if (!"UTC".equals(parsed.getId())
                && (parsed instanceof ZoneOffset || parsed.normalized() instanceof ZoneOffset)) {
            throw new NabehException("INVALID_TIMEZONE",
                    "Timezone must be an IANA region such as Africa/Cairo, or UTC");
        }
        return parsed;
    }

    private static CronExpression parseOrReject(String fiveField) {
        try {
            return CronExpression.parse("0 " + fiveField);
        } catch (RuntimeException e) {
            throw invalid("Cron expression is not valid");
        }
    }

    private static List<ZonedDateTime> nextOccurrences(CronExpression expression, ZonedDateTime start) {
        List<ZonedDateTime> occurrences = new ArrayList<>(GAP_SAMPLES);
        ZonedDateTime cursor = start;
        for (int i = 0; i < GAP_SAMPLES; i++) {
            ZonedDateTime next = expression.next(cursor);
            if (next == null) {
                break;
            }
            occurrences.add(next);
            cursor = next;
        }
        return occurrences;
    }

    static String gapMessage(Duration minInterval) {
        long minutes = minInterval.toMinutes();
        if (minutes % 60 == 0) {
            long hours = minutes / 60;
            return "Schedules must be at least " + hours + (hours == 1 ? " hour" : " hours") + " apart";
        }
        return "Schedules must be at least " + minutes + (minutes == 1 ? " minute" : " minutes") + " apart";
    }

    private static String dayLabel(String token) {
        String upper = token.toUpperCase(Locale.ROOT);
        return upper.charAt(0) + upper.substring(1).toLowerCase(Locale.ROOT);
    }

    private static NabehException invalid(String detail) {
        return new NabehException("INVALID_SCHEDULE", detail);
    }
}
