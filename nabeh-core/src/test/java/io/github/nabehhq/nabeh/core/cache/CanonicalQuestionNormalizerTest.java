package io.github.nabehhq.nabeh.core.cache;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CanonicalQuestionNormalizerTest {

    private final Clock fixedClockDay1 = Clock.fixed(Instant.parse("2026-10-19T10:00:00Z"), ZoneOffset.UTC);
    private final Clock fixedClockDay2 = Clock.fixed(Instant.parse("2026-10-20T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void normalize_englishPunctuationAndCase() {
        CanonicalQuestionNormalizer normalizer = new CanonicalQuestionNormalizer();
        String n1 = normalizer.normalize("Show paid orders?", fixedClockDay1);
        String n2 = normalizer.normalize("SHOW PAID ORDERS!!!", fixedClockDay1);
        String n3 = normalizer.normalize("Show paid orders.", fixedClockDay1);

        assertThat(n1).isEqualTo(n2).isEqualTo(n3);
        assertThat(n1).contains("order").contains("paid");
    }

    @Test
    void normalize_englishConversationalWrappers() {
        CanonicalQuestionNormalizer normalizer = new CanonicalQuestionNormalizer();
        String base = normalizer.normalize("paid orders", fixedClockDay1);
        String withPlease = normalizer.normalize("Please show me paid orders", fixedClockDay1);
        String withQuestion = normalizer.normalize("Can you please tell me the paid orders?", fixedClockDay1);
        String withList = normalizer.normalize("List all paid orders please", fixedClockDay1);

        assertThat(withPlease).isEqualTo(base);
        assertThat(withQuestion).isEqualTo(base);
        assertThat(withList).isEqualTo(base);
    }

    @Test
    void normalize_englishPermutationInvariance() {
        CanonicalQuestionNormalizer normalizer = new CanonicalQuestionNormalizer();
        String q1 = normalizer.normalize("paid orders in Cairo", fixedClockDay1);
        String q2 = normalizer.normalize("Cairo paid orders", fixedClockDay1);

        assertThat(q1).isEqualTo(q2);
    }

    @Test
    void normalize_arabicDiacriticsAndOrthography() {
        CanonicalQuestionNormalizer normalizer = new CanonicalQuestionNormalizer();
        // Tashkeel / Harakat
        String withTashkeel = normalizer.normalize("الْمَدْفُوعَةُ", fixedClockDay1);
        String withoutTashkeel = normalizer.normalize("المدفوعة", fixedClockDay1);
        assertThat(withTashkeel).isEqualTo(withoutTashkeel);

        // Alef variants: إ / أ / آ / ا
        String alef1 = normalizer.normalize("إجمالي المبيعات", fixedClockDay1);
        String alef2 = normalizer.normalize("اجمالي المبيعات", fixedClockDay1);
        String alef3 = normalizer.normalize("أجمالي المبيعات", fixedClockDay1);
        assertThat(alef1).isEqualTo(alef2).isEqualTo(alef3);

        // Taa Marbuta vs Haa: ة vs ه
        String taa1 = normalizer.normalize("الطلبات المدفوعة", fixedClockDay1);
        String taa2 = normalizer.normalize("الطلبات المدفوعه", fixedClockDay1);
        assertThat(taa1).isEqualTo(taa2);

        // Alef Maksura vs Yaa: ى vs ي
        String yaa1 = normalizer.normalize("إلى القاهرة", fixedClockDay1);
        String yaa2 = normalizer.normalize("الي القاهره", fixedClockDay1);
        assertThat(yaa1).isEqualTo(yaa2);

        // Tatweel / Kashida
        String tatweel = normalizer.normalize("طـــلــبــات", fixedClockDay1);
        String normal = normalizer.normalize("طلبات", fixedClockDay1);
        assertThat(tatweel).isEqualTo(normal);
    }

    @Test
    void normalize_arabicConversationalWrappers() {
        CanonicalQuestionNormalizer normalizer = new CanonicalQuestionNormalizer();
        String base = normalizer.normalize("الطلبات المدفوعه", fixedClockDay1);
        String q1 = normalizer.normalize("ما هي الطلبات المدفوعة؟", fixedClockDay1);
        String q2 = normalizer.normalize("اعرض لي الطلبات المدفوعة من فضلك", fixedClockDay1);
        String q3 = normalizer.normalize("لو سمحت اعرض الطلبات المدفوعة", fixedClockDay1);
        String q4 = normalizer.normalize("أريد قائمة الطلبات المدفوعة", fixedClockDay1);

        assertThat(q1).isEqualTo(base);
        assertThat(q2).isEqualTo(base);
        assertThat(q3).isEqualTo(base);
        assertThat(q4).isEqualTo(base);
    }

    @Test
    void normalize_preservesAggregationIntent() {
        CanonicalQuestionNormalizer normalizer = new CanonicalQuestionNormalizer();
        String listQuery = normalizer.normalize("paid orders", fixedClockDay1);
        String countQuery = normalizer.normalize("how many paid orders", fixedClockDay1);
        assertThat(countQuery).isNotEqualTo(listQuery);

        String arListQuery = normalizer.normalize("الطلبات المدفوعة", fixedClockDay1);
        String arCountQuery = normalizer.normalize("كم عدد الطلبات المدفوعة؟", fixedClockDay1);
        assertThat(arCountQuery).isNotEqualTo(arListQuery);
    }

    @Test
    void normalize_relativeTemporalWindowInvalidatesAcrossDays() {
        CanonicalQuestionNormalizer normalizer = new CanonicalQuestionNormalizer();

        // Static query: same key across day 1 and day 2
        String staticDay1 = normalizer.normalize("paid orders in Cairo", fixedClockDay1);
        String staticDay2 = normalizer.normalize("paid orders in Cairo", fixedClockDay2);
        assertThat(staticDay1).isEqualTo(staticDay2);

        // Relative temporal query ("today" / "اليوم"): key changes across days to prevent stale cache
        String relDay1 = normalizer.normalize("Show paid orders today", fixedClockDay1);
        String relDay2 = normalizer.normalize("Show paid orders today", fixedClockDay2);
        assertThat(relDay1).isNotEqualTo(relDay2);

        // Same day relative queries match
        String relDay1Again = normalizer.normalize("Please show paid orders today?", fixedClockDay1);
        assertThat(relDay1Again).isEqualTo(relDay1);

        // Arabic relative query ("اليوم")
        String arDay1 = normalizer.normalize("طلبات اليوم", fixedClockDay1);
        String arDay2 = normalizer.normalize("طلبات اليوم", fixedClockDay2);
        assertThat(arDay1).isNotEqualTo(arDay2);
    }
}
