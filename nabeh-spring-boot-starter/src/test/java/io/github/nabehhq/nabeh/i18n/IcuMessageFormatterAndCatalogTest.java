package io.github.nabehhq.nabeh.i18n;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.ibm.icu.util.ULocale;

import io.github.nabehhq.nabeh.core.continuation.ContinuationAnswerFormatter;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class IcuMessageFormatterAndCatalogTest {

    private final IcuMessageFormatter formatter = new IcuMessageFormatter();
    private final MessageCatalog catalog = MessageCatalog.loadDefault();

    @Test
    void arabicPluralsUseCldrCategoriesWithLatinDigits() {
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 0))).isEqualTo("لا توجد صفوف");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 1))).isEqualTo("صف واحد");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 2))).isEqualTo("صفان");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 3))).isEqualTo("3 صفوف");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 10))).isEqualTo("10 صفوف");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 11))).isEqualTo("11 صفاً").contains("11")
                .doesNotContain("١١");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 99))).isEqualTo("99 صفاً");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 100))).isEqualTo("100 صف");
        assertThat(catalog.format("ar", "common.rowsCount", Map.of("count", 101))).isEqualTo("101 صف");
    }

    @Test
    void frenchDoubleOptionalApostrophesStayLiteral() {
        assertThat(formatter.format("L'utilisateur {name} vient d'afficher {count} ''lignes''", "fr-FR", "fr",
                Map.of("name", "Ali", "count", 4))).isEqualTo("L'utilisateur Ali vient d'afficher 4 'lignes'");
    }

    @Test
    void continuationMessagesFormatInEnglishAndArabic() {
        assertThat(catalog.format("en", ContinuationAnswerFormatter.pageSummary(0, 7, 7L, false, false, false, 100)))
                .isEqualTo("Showing all 7 matching rows.");
        assertThat(catalog.format("ar", ContinuationAnswerFormatter.pageSummary(0, 7, 7L, false, false, false, 100)))
                .isEqualTo("عرض جميع الصفوف (7 صفوف).");
        assertThat(catalog.format("en", ContinuationAnswerFormatter.showAllCeiling(50, 200, true)))
                .contains("50-row per-request limit").contains("(up to 200 rows)").contains("CSV/XLSX");
        assertThat(catalog.format("ar", ContinuationAnswerFormatter.capExceeded(200, false))).contains("200")
                .doesNotContain("٢٠٠");
    }

    @Test
    void enabledSubtagStillLoadsBaseAndDefaultCatalogForFallback(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("locales.json"),
                """
                        {
                          "locales": [
                            { "tag": "fr", "englishName": "French", "nativeName": "Français", "direction": "ltr", "formatLocale": "fr-FR" },
                            { "tag": "fr-CA", "englishName": "French (Canada)", "nativeName": "Français (Canada)", "direction": "ltr", "formatLocale": "fr-CA" }
                          ]
                        }
                        """);
        Path msgDir = tempDir.resolve("messages");
        Files.createDirectories(msgDir);
        Files.writeString(msgDir.resolve("fr.json"), """
                { "common": { "cancel": "Annuler" } }
                """);
        Files.writeString(msgDir.resolve("fr-CA.json"), """
                { "common": { "signOut": "Se déconnecter" } }
                """);

        LocaleRegistry registry = LocaleRegistry.load(
                List.of(LocaleRegistry.DEFAULT_LOCATION, "file:" + tempDir.toAbsolutePath()), "en", List.of("fr-CA"));
        MessageCatalog merged = MessageCatalog.load(registry, formatter);

        assertThat(merged.format("fr-CA", "common.signOut")).isEqualTo("Se déconnecter");
        assertThat(merged.format("fr-CA", "common.cancel")).isEqualTo("Annuler");
        assertThat(merged.format("fr-CA", "common.save")).isEqualTo("Save");
    }

    @Test
    void effectiveULocalePreservesRegionAndSwitchesOnCrossLanguageFallback() {
        ULocale enGb = IcuMessageFormatter.effectiveULocale("en-GB", "en");
        assertThat(enGb.getLanguage()).isEqualTo("en");
        assertThat(enGb.getCountry()).isEqualTo("GB");
        assertThat(enGb.getKeywordValue("numbers")).isEqualTo("latn");

        ULocale arEg = IcuMessageFormatter.effectiveULocale("ar-EG", "ar");
        assertThat(arEg.getLanguage()).isEqualTo("ar");
        assertThat(arEg.getCountry()).isEqualTo("EG");
        assertThat(arEg.getKeywordValue("numbers")).isEqualTo("latn");

        ULocale fallback = IcuMessageFormatter.effectiveULocale("fr-CA", "en");
        assertThat(fallback.getLanguage()).isEqualTo("en");
        assertThat(fallback.getKeywordValue("numbers")).isEqualTo("latn");
    }

    @Test
    void formatsSameCachedKeyConcurrentlyWithoutCrossTalk() throws Exception {
        List<Map.Entry<Integer, String>> cases = List.of(Map.entry(0, "لا توجد صفوف"), Map.entry(1, "صف واحد"),
                Map.entry(2, "صفان"), Map.entry(3, "3 صفوف"), Map.entry(11, "11 صفاً"), Map.entry(99, "99 صفاً"),
                Map.entry(100, "100 صف"), Map.entry(101, "101 صف"));
        int threads = cases.size();
        int iterations = 250;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(threads);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                final Map.Entry<Integer, String> expected = cases.get(t);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                    for (int i = 0; i < iterations; i++) {
                        String actual = catalog.format("ar", "common.rowsCount", Map.of("count", expected.getKey()));
                        assertThat(actual).isEqualTo(expected.getValue());
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        }
    }
}
