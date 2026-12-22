package io.github.nabehhq.nabeh.core.i18n;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.nabehhq.nabeh.core.cache.CanonicalQuestionNormalizer;
import io.github.nabehhq.nabeh.core.continuation.ContinuationAction;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntent;
import io.github.nabehhq.nabeh.core.continuation.ContinuationIntentClassifier;
import io.github.nabehhq.nabeh.core.guard.DmlIntentGuard;
import io.github.nabehhq.nabeh.core.guard.SqlLimits;
import io.github.nabehhq.nabeh.core.semantic.SchemaPromptRenderer;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LanguagePacksTest {

    @TempDir
    Path tempDir;

    @Test
    void loadsEnglishAndArabicPacksAndEnforcesDmlEvenWhenEnglishIsDisabled() {
        LocaleRegistry arOnly = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION), "ar", List.of("ar"));
        LanguagePacks packs = LanguagePacks.load(arOnly);
        DmlIntentGuard guard = new DmlIntentGuard(packs);

        assertThat(guard.check("Delete all customers").mutative()).isTrue();
        assertThat(guard.check("احذف جميع العملاء").mutative()).isTrue();
        assertThat(guard.check("Show top 10 orders").mutative()).isFalse();
    }

    @Test
    void detectsSingleNonDefaultScriptAndFallsBackOnMixedScriptOrSharedLatin() {
        LanguagePacks packs = LanguagePacks.loadDefault();

        assertThat(packs.detectLanguage("عرض العملاء", "en")).isEqualTo("ar");
        assertThat(packs.detectLanguage("Show orders", "en")).isEqualTo("en");
        assertThat(packs.detectLanguage("Show orders", "ar")).isEqualTo("ar");
        assertThat(packs.detectLanguage("Show orders", "invalid-tag")).isEqualTo("en");
        assertThat(packs.detectLanguage("مرحبا hello", "ar")).isEqualTo("ar");
    }

    @Test
    void neverReturnsDisabledDefaultLocaleFromDetectLanguageOrAnswerRules() {
        LocaleRegistry arOnly = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION), "en", List.of("ar"));
        LanguagePacks packs = LanguagePacks.load(arOnly);

        assertThat(packs.detectLanguage("Show orders", "en")).isEqualTo("ar");
        assertThat(packs.detectLanguage("Show orders", "invalid-tag")).isEqualTo("ar");
        assertThat(packs.answerPromptRules("en")).isEqualTo(packs.pack("ar").orElseThrow().answerPromptRules());
    }

    @Test
    void preservesNullDetectedLanguageForRawContinuationSymbols() {
        ContinuationIntentClassifier classifier = new ContinuationIntentClassifier(LanguagePacks.loadDefault(), null);

        ContinuationIntent next = classifier.classify(">>", "ar");
        assertThat(next.action()).isEqualTo(ContinuationAction.NEXT_PAGE);
        assertThat(next.detectedLanguage()).isNull();

        ContinuationIntent prev = classifier.classify("<<", "en");
        assertThat(prev.action()).isEqualTo(ContinuationAction.PREV_PAGE);
        assertThat(prev.detectedLanguage()).isNull();
    }

    @Test
    void foldsExtendedArabicIndicDigitsAndHandlesAttachedPrefixAndConjunction() {
        LanguagePacks packs = LanguagePacks.loadDefault();
        assertThat(packs.foldDigits("١٢٣ ٤٥٦")).isEqualTo("123 456");

        ContinuationIntentClassifier classifier = new ContinuationIntentClassifier(packs, null);
        assertThat(classifier.classify("والمزيد").action()).isEqualTo(ContinuationAction.NEXT_PAGE);
        assertThat(classifier.classify("اعرض ال50 التالية").action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(SqlLimits.hasExplicitRowLimit("أعلى 10 عملاء", packs)).isTrue();
        assertThat(SqlLimits.hasExplicitRowLimit("top 5 orders", packs)).isTrue();
    }

    @Test
    void supportsSyntheticFrenchPackEndToEndWithoutJavaChanges() throws Exception {
        Files.writeString(tempDir.resolve("locales.json"),
                """
                        {
                          "defaultLocale": "en",
                          "locales": [
                            { "tag": "fr", "englishName": "French", "nativeName": "Français", "direction": "ltr", "formatLocale": "fr-FR" }
                          ]
                        }
                        """);
        Path frPack = tempDir.resolve("packs/fr");
        Files.createDirectories(frPack);
        Files.writeString(frPack.resolve("pack.yaml"), """
                tag: fr
                fold-strategy: default
                unicode-blocks: []
                digit-zero-codepoints: []
                """);
        Files.writeString(frPack.resolve("continuation-lexicon.yaml"), """
                preambles: [montre]
                polite-tails: [merci]
                linkers: [de]
                next-keywords: [suivant, encore]
                next-multiword-phrases: []
                prev-keywords: [precedent]
                prev-multiword-phrases: []
                page-nouns: [page]
                first-modifiers: [premiere]
                first-multiword-phrases: []
                all-keywords: [tout]
                result-nouns: [lignes]
                disqualifier-nouns: [details]
                """);
        Files.writeString(frPack.resolve("dml-intent-lexicon.yaml"), """
                lookahead-tokens: 6
                mutative-verbs: [supprimer]
                ambiguous-verbs: []
                preambles: [veuillez]
                read-intent-nouns: []
                data-object-nouns: []
                """);
        Files.writeString(frPack.resolve("normalizer.yaml"), """
                stop-words: [afficher, les]
                temporal-patterns: ["\\\\baujourd'hui\\\\b"]
                explicit-row-limit-patterns: ["(?i)\\\\btop\\\\s+\\\\d+\\\\b"]
                attached-prefix-patterns: []
                conjunction-prefix: ""
                """);
        Files.writeString(frPack.resolve("planner-prompt-rules.md"), "French rule: keep literals in data language.");
        Files.writeString(frPack.resolve("answer-prompt-rules.md"), "Répondez en français.");

        LocaleRegistry registry = LocaleRegistry.load(
                List.of(LocaleRegistry.DEFAULT_LOCATION, tempDir.toUri().toString()), "en", List.of("en", "ar", "fr"));
        LanguagePacks packs = LanguagePacks.load(registry);

        assertThat(new DmlIntentGuard(packs).check("Veuillez supprimer tous les clients").mutative()).isTrue();
        assertThat(new ContinuationIntentClassifier(packs, null).classify("montre suivant merci", "fr").action())
                .isEqualTo(ContinuationAction.NEXT_PAGE);
        assertThat(new CanonicalQuestionNormalizer(packs).normalize("Afficher les commandes aujourd'hui",
                Clock.fixed(Instant.parse("2026-12-22T00:00:00Z"), ZoneOffset.UTC))).contains("|temporal:2026-12-22")
                        .doesNotContain("afficher").doesNotContain("les");

        SemanticModel model = new SemanticModel(1, "retail", "h2",
                List.of(new SemanticTable("orders", "Orders", List.of(), List.of(), List
                        .of(new SemanticColumn("status", "VARCHAR", false, "Status", List.of(), List.of("PAID"), null)),
                        List.of())),
                List.of(), List.of(), new SemanticSettings(100, 1000));
        SchemaPromptRenderer renderer = new SchemaPromptRenderer(registry, packs, "en", Clock.systemUTC(), 16_000);
        String prompt = renderer.render(model, SchemaPromptSelection.full(model), "fr");
        assertThat(prompt).contains("French rule: keep literals in data language.")
                .contains("Sample values (English): [\"PAID\"]");
        assertThat(packs.answerPromptRules("fr")).isEqualTo("Répondez en français.");
    }

    @Test
    void rejectsNestedQuantifierRegexAndOversizedPromptRules() throws Exception {
        Files.writeString(tempDir.resolve("locales.json"),
                """
                        {
                          "defaultLocale": "en",
                          "locales": [
                            { "tag": "xx", "englishName": "Test", "nativeName": "Test", "direction": "ltr", "formatLocale": "en" }
                          ]
                        }
                        """);
        Path xxPack = tempDir.resolve("packs/xx");
        Files.createDirectories(xxPack);
        Files.writeString(xxPack.resolve("normalizer.yaml"), """
                stop-words: []
                temporal-patterns: ["(a+)+$"]
                explicit-row-limit-patterns: []
                attached-prefix-patterns: []
                conjunction-prefix: ""
                """);
        LocaleRegistry registry = LocaleRegistry
                .load(List.of(LocaleRegistry.DEFAULT_LOCATION, tempDir.toUri().toString()), "en", List.of("en", "xx"));
        assertThatThrownBy(() -> LanguagePacks.load(registry)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("nested quantifier");

        Files.writeString(xxPack.resolve("normalizer.yaml"), """
                stop-words: []
                temporal-patterns: []
                explicit-row-limit-patterns: []
                attached-prefix-patterns: []
                conjunction-prefix: ""
                """);
        Files.writeString(xxPack.resolve("planner-prompt-rules.md"),
                "x".repeat(LanguagePacks.MAX_PROMPT_RULES_CHARS + 1));
        assertThatThrownBy(() -> LanguagePacks.load(registry, Map.of())).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("2048");
    }
}
