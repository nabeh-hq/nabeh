package io.github.nabehhq.nabeh.core.guard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DmlIntentGuardTest {

    @Test
    void detectsEnglishDelete() {
        DmlIntentGuard guard = new DmlIntentGuard();
        DmlIntentGuard.DmlIntentResult result = guard.check("delete Ahmed Hassan from customers");
        assertThat(result.mutative()).isTrue();
        assertThat(result.matchedPhrase()).isEqualTo("delete");
    }

    @Test
    void detectsEnglishRemove() {
        DmlIntentGuard guard = new DmlIntentGuard();
        DmlIntentGuard.DmlIntentResult result = guard.check("remove all inactive accounts");
        assertThat(result.mutative()).isTrue();
        assertThat(result.matchedPhrase()).isEqualTo("remove");
    }

    @Test
    void detectsEnglishUpdate() {
        DmlIntentGuard guard = new DmlIntentGuard();
        DmlIntentGuard.DmlIntentResult result = guard.check("update the city of Sara to Cairo");
        assertThat(result.mutative()).isTrue();
        assertThat(result.matchedPhrase()).isEqualTo("update");
    }

    @Test
    void detectsClearAll() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("clear all customers").mutative()).isTrue();
        assertThat(guard.check("clear the customers table").mutative()).isTrue();
    }

    @Test
    void detectsArabicDelete() {
        DmlIntentGuard guard = new DmlIntentGuard();
        DmlIntentGuard.DmlIntentResult result = guard.check("احذف ahmed hassan من العملاء");
        assertThat(result.mutative()).isTrue();
    }

    @Test
    void detectsArabicUpdate() {
        DmlIntentGuard guard = new DmlIntentGuard();
        DmlIntentGuard.DmlIntentResult result = guard.check("عدّل عنوان السارة");
        assertThat(result.mutative()).isTrue();
    }

    @Test
    void detectsHamzaVariantOfArabicDelete() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("إحذف العميل").mutative()).isTrue();
    }

    @Test
    void allowsSelectQuestions() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("show me all customers").mutative()).isFalse();
        assertThat(guard.check("what is the total revenue?").mutative()).isFalse();
    }

    @Test
    void doesNotFlagArabicWordsThatOnlyShareAStem() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("اعرض سجلات الطلبات").mutative()).isFalse();
        assertThat(guard.check("الغير مدفوع").mutative()).isFalse();
        assertThat(guard.check("ما هو تغير الإيراد").mutative()).isFalse();
        assertThat(guard.check("اعرض العملاء غير المدفوعين").mutative()).isFalse();
    }

    @Test
    void doesNotFlagPastTenseAdded() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("list customers added last month").mutative()).isFalse();
    }

    @Test
    void doesNotFlagCreateReportOrReadVerbs() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("create a report of sales").mutative()).isFalse();
        assertThat(guard.check("set a filter on city").mutative()).isFalse();
        assertThat(guard.check("change the grouping to month").mutative()).isFalse();
        assertThat(guard.check("add totals by category").mutative()).isFalse();
    }

    @Test
    void flagsAmbiguousVerbWhenItNamesStoredData() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("add the sales figures").mutative()).isTrue();
        assertThat(guard.check("change the customer name").mutative()).isTrue();
    }

    @Test
    void stripsPoliteAndAdverbPreambles() {
        DmlIntentGuard guard = new DmlIntentGuard();
        assertThat(guard.check("please delete all orders").mutative()).isTrue();
        assertThat(guard.check("can you remove duplicates?").mutative()).isTrue();
        assertThat(guard.check("just delete all orders").mutative()).isTrue();
        assertThat(guard.check("kindly remove the duplicates").mutative()).isTrue();
        assertThat(guard.check("من فضلك احذف العميل").mutative()).isTrue();
    }

    @Test
    void customPhraseViaConfig() {
        DmlIntentGuard guard = new DmlIntentGuard(List.of("destroy"));
        DmlIntentGuard.DmlIntentResult result = guard.check("destroy all data");
        assertThat(result.mutative()).isTrue();
    }

    @Test
    void customArabicPhraseUsesLetterBoundaries() {
        DmlIntentGuard guard = new DmlIntentGuard(List.of("دمر"));
        assertThat(guard.check("دمر كل البيانات").mutative()).isTrue();
        assertThat(guard.check("دمرت البيانات").mutative()).isFalse();
    }

    @Test
    void lexiconFileSuppliesTheWordLists() throws Exception {
        Path lexicon = Files.createTempFile("dml-intent", ".yaml");
        try {
            Files.writeString(lexicon, """
                    lookahead-tokens: 4
                    english-mutative-verbs: [zap]
                    english-ambiguous-verbs: []
                    arabic-mutative-verbs: [احذف]
                    preambles: [please]
                    read-intent-nouns: []
                    data-object-nouns: []
                    """);
            DmlIntentGuard guard = new DmlIntentGuard(DmlIntentLexicon.load(lexicon.toString()), List.of());
            assertThat(guard.check("zap the archive").mutative()).isTrue();
            assertThat(guard.check("delete the archive").mutative()).isFalse();
            assertThat(guard.check("احذف الأرشيف").mutative()).isTrue();
        } finally {
            Files.deleteIfExists(lexicon);
        }
    }

    @Test
    void missingLexiconKeyFailsLoudly() {
        assertThatThrownBy(() -> DmlIntentLexicon.parse("english-mutative-verbs: [delete]\n"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("missing");
    }
}
