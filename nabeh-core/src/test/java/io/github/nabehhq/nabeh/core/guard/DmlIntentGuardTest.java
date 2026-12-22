package io.github.nabehhq.nabeh.core.guard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;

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
    void customPhraseViaConfig() throws Exception {
        Path overlay = Files.createTempDirectory("dml-overlay");
        Path enPack = overlay.resolve("packs/en");
        Files.createDirectories(enPack);
        Files.writeString(enPack.resolve("dml-intent-lexicon.yaml"), """
                mutative-verbs: [destroy]
                """);
        LocaleRegistry reg = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION, overlay.toUri().toString()),
                "en", List.of("en", "ar"));
        DmlIntentGuard guard = new DmlIntentGuard(LanguagePacks.load(reg));
        DmlIntentGuard.DmlIntentResult result = guard.check("destroy all data");
        assertThat(result.mutative()).isTrue();
    }

    @Test
    void customArabicPhraseUsesLetterBoundaries() throws Exception {
        Path overlay = Files.createTempDirectory("dml-ar-overlay");
        Path arPack = overlay.resolve("packs/ar");
        Files.createDirectories(arPack);
        Files.writeString(arPack.resolve("dml-intent-lexicon.yaml"), """
                mutative-verbs: [دمر]
                """);
        LocaleRegistry reg = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION, overlay.toUri().toString()),
                "en", List.of("en", "ar"));
        DmlIntentGuard guard = new DmlIntentGuard(LanguagePacks.load(reg));
        assertThat(guard.check("دمر كل البيانات").mutative()).isTrue();
        assertThat(guard.check("دمرت البيانات").mutative()).isFalse();
    }

    @Test
    void packOverlayAddsMutativeVerbsAdditively() throws Exception {
        Path overlay = Files.createTempDirectory("dml-intent-pack");
        Path enPack = overlay.resolve("packs/en");
        Files.createDirectories(enPack);
        Files.writeString(enPack.resolve("dml-intent-lexicon.yaml"), """
                lookahead-tokens: 4
                mutative-verbs: [zap]
                preambles: [please]
                """);
        LocaleRegistry reg = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION, overlay.toUri().toString()),
                "en", List.of("en", "ar"));
        DmlIntentGuard guard = new DmlIntentGuard(LanguagePacks.load(reg));
        assertThat(guard.check("zap the archive").mutative()).isTrue();
        assertThat(guard.check("delete the archive").mutative()).isTrue();
        assertThat(guard.check("احذف الأرشيف").mutative()).isTrue();
    }

    @Test
    void invalidPackYamlFailsLoudly() throws Exception {
        Path overlay = Files.createTempDirectory("dml-bad-pack");
        Path enPack = overlay.resolve("packs/en");
        Files.createDirectories(enPack);
        Files.writeString(enPack.resolve("dml-intent-lexicon.yaml"), "mutative-verbs: [unterminated\n");
        LocaleRegistry reg = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION, overlay.toUri().toString()),
                "en", List.of("en", "ar"));
        assertThatThrownBy(() -> LanguagePacks.load(reg)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to parse YAML");
    }
}
