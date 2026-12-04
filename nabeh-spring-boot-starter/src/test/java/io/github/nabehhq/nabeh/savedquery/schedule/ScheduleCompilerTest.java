package io.github.nabehhq.nabeh.savedquery.schedule;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.NabehException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScheduleCompilerTest {

    private final ScheduleCompiler compiler = new ScheduleCompiler();
    private final Duration minimum = Duration.ofHours(1);
    private final Instant now = Instant.parse("2026-10-30T10:00:00Z");

    @Test
    void presetsCompileToFiveFieldCronAndEnglishSummaries() {
        assertThat(compile("DAILY", "08:00", null, null).cron()).isEqualTo("0 8 * * *");
        assertThat(compile("DAILY", "08:00", null, null).summary()).isEqualTo("Every day at 08:00");

        assertThat(compile("WEEKDAYS", "08:00", null, null).cron()).isEqualTo("0 8 * * MON-FRI");
        assertThat(compile("WEEKDAYS", "08:00", null, null).summary()).isEqualTo("Weekdays at 08:00");

        ScheduleCompiler.Compiled weekly = compile("WEEKLY", "08:00", List.of("WED", "MON"), null);
        assertThat(weekly.cron()).isEqualTo("0 8 * * MON,WED");
        assertThat(weekly.summary()).isEqualTo("Weekly on Mon, Wed at 08:00");

        ScheduleCompiler.Compiled monthly = compile("MONTHLY", "08:15", null, 1);
        assertThat(monthly.cron()).isEqualTo("15 8 1 * *");
        assertThat(monthly.summary()).isEqualTo("Monthly on day 1 at 08:15");
    }

    @Test
    void monthlyRejectsDaysOutside1Through28() {
        for (int day : List.of(0, 29, 30, 31)) {
            assertThatThrownBy(() -> compile("MONTHLY", "08:00", null, day)).isInstanceOf(NabehException.class)
                    .extracting(error -> ((NabehException) error).getErrorCode()).isEqualTo("INVALID_SCHEDULE");
        }
    }

    @Test
    void weeklyRejectsAnEmptyDaySetAndDuplicates() {
        assertThatThrownBy(() -> compile("WEEKLY", "08:00", List.of(), null)).isInstanceOf(NabehException.class)
                .hasMessageContaining("at least one weekday");
        assertThatThrownBy(() -> compile("WEEKLY", "08:00", List.of("MON", "MON"), null))
                .isInstanceOf(NabehException.class).hasMessageContaining("more than once");
    }

    @Test
    void advancedRejectsSixFieldsAndASubHourGapAndAcceptsHourly() {
        assertThatThrownBy(() -> cron("0 */30 * * * *")).isInstanceOf(NabehException.class)
                .hasMessageContaining("five fields");
        assertThatThrownBy(() -> cron("*/30 * * * *")).isInstanceOf(NabehException.class)
                .hasMessageContaining("at least 1 hour apart");

        ScheduleCompiler.Compiled hourly = cron("0 * * * *");
        assertThat(hourly.cron()).isEqualTo("0 * * * *");
        assertThat(hourly.summary()).isEqualTo("Cron 0 * * * *");
    }

    @Test
    void utcIsAcceptedAndOffsetsAndAbbreviationsAreRejected() {
        ScheduleCompiler.Compiled utc = compiler
                .compile(new ScheduleCompiler.Input("UTC", "DAILY", "08:00", null, null, null), minimum, now);
        assertThat(utc.timezone()).isEqualTo("UTC");

        for (String zone : List.of("Z", "+02:00", "EST", "GMT+2")) {
            assertThatThrownBy(() -> compiler
                    .compile(new ScheduleCompiler.Input(zone, "DAILY", "08:00", null, null, null), minimum, now))
                            .isInstanceOf(NabehException.class)
                            .extracting(error -> ((NabehException) error).getErrorCode()).isEqualTo("INVALID_TIMEZONE");
        }
    }

    @Test
    void linkedZoneIsStoredAsTheIdJavaReturns() {
        ScheduleCompiler.Compiled eastern = compiler
                .compile(new ScheduleCompiler.Input("US/Eastern", "DAILY", "08:00", null, null, null), minimum, now);
        assertThat(eastern.timezone()).isEqualTo("US/Eastern");
        assertThat(eastern.timezone()).isEqualTo(ZoneId.of("US/Eastern").getId());
    }

    private ScheduleCompiler.Compiled compile(String preset, String time, List<String> days, Integer day) {
        return compiler.compile(new ScheduleCompiler.Input("Africa/Cairo", preset, time, days, day, null), minimum,
                now);
    }

    private ScheduleCompiler.Compiled cron(String fiveOrSix) {
        return compiler.compile(new ScheduleCompiler.Input("UTC", null, null, null, null, fiveOrSix), minimum, now);
    }
}
