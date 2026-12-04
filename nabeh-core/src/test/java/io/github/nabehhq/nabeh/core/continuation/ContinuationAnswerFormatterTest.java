package io.github.nabehhq.nabeh.core.continuation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContinuationAnswerFormatterTest {

    @Test
    void formatPageSummaryDistinguishesShowAllFromFinalPageInEnglishAndArabic() {
        assertThat(ContinuationAnswerFormatter.formatPageSummary("en", 0, 7, 7L, false, false, false, 100))
                .isEqualTo("Showing all 7 matching rows.");
        assertThat(ContinuationAnswerFormatter.formatPageSummary("ar", 0, 7, 7L, false, false, false, 100))
                .isEqualTo("عرض جميع الصفوف (7 صفاً).");

        assertThat(ContinuationAnswerFormatter.formatPageSummary("en", 10, 2, 12L, false, false, false, 100))
                .isEqualTo("Showing the final 2 rows (11–12 of 12).");
        assertThat(ContinuationAnswerFormatter.formatPageSummary("en", 10, 2, null, false, false, false, 100))
                .isEqualTo("Showing the final 2 rows (11–12).");

        assertThat(ContinuationAnswerFormatter.formatPageSummary("ar", 10, 2, 12L, false, false, false, 100))
                .isEqualTo("عرض آخر 2 صفاً (الصفوف 11–12 من أصل 12).");
        assertThat(ContinuationAnswerFormatter.formatPageSummary("ar", 10, 2, null, false, false, false, 100))
                .isEqualTo("عرض آخر 2 صفاً (الصفوف 11–12).");
    }

    @Test
    void formatPageOutOfRangeIncludesAvailablePagesWhenTotalIsKnown() {
        assertThat(ContinuationAnswerFormatter.formatPageOutOfRange("en", 5, 25L, 10))
                .isEqualTo("No results found on page 5 (3 pages available for 25 rows).");
        assertThat(ContinuationAnswerFormatter.formatPageOutOfRange("en", 2, 5L, 10))
                .isEqualTo("No results found on page 2 (1 page available for 5 rows).");
        assertThat(ContinuationAnswerFormatter.formatPageOutOfRange("en", 5, null, 10))
                .isEqualTo("No results found on page 5.");

        assertThat(ContinuationAnswerFormatter.formatPageOutOfRange("ar", 5, 25L, 10))
                .isEqualTo("لا توجد نتائج في الصفحة رقم 5 (تتوفر 3 صفحات لـ 25 صفاً).");
        assertThat(ContinuationAnswerFormatter.formatPageOutOfRange("ar", 5, null, 10))
                .isEqualTo("لا توجد نتائج في الصفحة رقم 5.");
    }
}
