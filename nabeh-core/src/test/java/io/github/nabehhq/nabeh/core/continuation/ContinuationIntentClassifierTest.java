package io.github.nabehhq.nabeh.core.continuation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticSettings;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;

import static org.assertj.core.api.Assertions.assertThat;

class ContinuationIntentClassifierTest {

    private final ContinuationIntentClassifier classifier = new ContinuationIntentClassifier(
            LanguagePacks.loadDefault(), buildModel());

    @ParameterizedTest
    @CsvSource({ "continue, NEXT_PAGE, en", "more, NEXT_PAGE, en", "more please, NEXT_PAGE, en",
            "show more, NEXT_PAGE, en", "show more results, NEXT_PAGE, en", "next, NEXT_PAGE, en",
            "next page, NEXT_PAGE, en", "keep going, NEXT_PAGE, en", "go on, NEXT_PAGE, en", "المزيد, NEXT_PAGE, ar",
            "استمر, NEXT_PAGE, ar", "كمل, NEXT_PAGE, ar", "كمل لو سمحت, NEXT_PAGE, ar", "التالي, NEXT_PAGE, ar",
            "الصفحة التالية, NEXT_PAGE, ar", "المزيد من فضلك, NEXT_PAGE, ar", "previous, PREV_PAGE, en",
            "prev, PREV_PAGE, en", "back, PREV_PAGE, en", "previous page, PREV_PAGE, en", "السابق, PREV_PAGE, ar",
            "الصفحة السابقة, PREV_PAGE, ar", "ارجع, PREV_PAGE, ar", "show all, SHOW_ALL, en",
            "everything, SHOW_ALL, en", "كل النتائج, SHOW_ALL, ar", "عرض الكل, SHOW_ALL, ar", "the rest, NEXT_PAGE, en",
            "rest of results, NEXT_PAGE, en", "الباقي, NEXT_PAGE, ar", "بقية النتائج, NEXT_PAGE, ar",
            "first page, GOTO_PAGE, en", "start over, GOTO_PAGE, en", "الصفحة الأولى, GOTO_PAGE, ar" })
    void classifiesBilingualContinuationCommands(String utterance, ContinuationAction expectedAction,
            String expectedLang) {
        ContinuationIntent intent = classifier.classify(utterance);

        assertThat(intent.action()).isEqualTo(expectedAction);
        assertThat(intent.detectedLanguage()).isEqualTo(expectedLang);
        assertThat(intent.isContinuation()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = { "...", "…", ">>", ">" })
    void classifiesNextSymbolsWithNullLanguage(String symbol) {
        ContinuationIntent intent = classifier.classify(symbol);
        assertThat(intent.action()).isEqualTo(ContinuationAction.NEXT_PAGE);
        assertThat(intent.detectedLanguage()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = { "<<", "<" })
    void classifiesPrevSymbolsWithNullLanguage(String symbol) {
        ContinuationIntent intent = classifier.classify(symbol);
        assertThat(intent.action()).isEqualTo(ContinuationAction.PREV_PAGE);
        assertThat(intent.detectedLanguage()).isNull();
    }

    @Test
    void parsesNextNWithEnglishAndArabicNumerals() {
        ContinuationIntent a = classifier.classify("next 50");
        assertThat(a.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(a.requestedCount()).isEqualTo(50);

        ContinuationIntent b = classifier.classify("show 25 more rows");
        assertThat(b.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(b.requestedCount()).isEqualTo(25);

        ContinuationIntent c = classifier.classify("50 more");
        assertThat(c.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(c.requestedCount()).isEqualTo(50);

        ContinuationIntent d = classifier.classify("اعرض ٥٠ أكثر");
        assertThat(d.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(d.requestedCount()).isEqualTo(50);

        ContinuationIntent e = classifier.classify("الـ 50 التالية");
        assertThat(e.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(e.requestedCount()).isEqualTo(50);

        ContinuationIntent f = classifier.classify("هات 30 كمان");
        assertThat(f.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(f.requestedCount()).isEqualTo(30);
    }

    @Test
    void enforcesGuardrail1RequiringAtLeastOneNextKeywordInNextN() {
        assertThat(classifier.classify("50").action()).isEqualTo(ContinuationAction.NONE);
        assertThat(classifier.classify("٥٠").action()).isEqualTo(ContinuationAction.NONE);
        assertThat(classifier.classify("show 10 rows").action()).isEqualTo(ContinuationAction.NONE);
        assertThat(classifier.classify("give me 25 results").action()).isEqualTo(ContinuationAction.NONE);
        assertThat(classifier.classify("اعرض 20").action()).isEqualTo(ContinuationAction.NONE);
    }

    @Test
    void parsesGotoPageCommands() {
        ContinuationIntent p3 = classifier.classify("page 3");
        assertThat(p3.action()).isEqualTo(ContinuationAction.GOTO_PAGE);
        assertThat(p3.targetPage()).isEqualTo(3);

        ContinuationIntent go5 = classifier.classify("go to page 5");
        assertThat(go5.action()).isEqualTo(ContinuationAction.GOTO_PAGE);
        assertThat(go5.targetPage()).isEqualTo(5);

        ContinuationIntent ar3 = classifier.classify("صفحة ٣");
        assertThat(ar3.action()).isEqualTo(ContinuationAction.GOTO_PAGE);
        assertThat(ar3.targetPage()).isEqualTo(3);

        ContinuationIntent first = classifier.classify("first page");
        assertThat(first.action()).isEqualTo(ContinuationAction.GOTO_PAGE);
        assertThat(first.targetPage()).isEqualTo(1);
    }

    @Test
    void parsesShowAllWithOptionalLinkerAndNoun() {
        assertThat(classifier.classify("show all").action()).isEqualTo(ContinuationAction.SHOW_ALL);
        assertThat(classifier.classify("all of the results").action()).isEqualTo(ContinuationAction.SHOW_ALL);
        assertThat(classifier.classify("كل النتائج").action()).isEqualTo(ContinuationAction.SHOW_ALL);
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "   ", "show more orders", "filter by status = pending", "explain that",
            "what about Egypt?", "continue analyzing", "more details", "next week", "top 10 customers", "أكمل التقرير",
            "اعرض المزيد من الطلبات", "العملاء التاليين", "مزيد من التفاصيل", "more vip", "next 200000", "more of",
            "next the", "all of", "المزيد من", "كل من" })
    void rejectsAnalyticalOrSchemaBearingFollowUps(String utterance) {
        assertThat(classifier.classify(utterance).action()).isEqualTo(ContinuationAction.NONE);
    }

    @Test
    void matchesOverlayPhrasesAsNextPage() throws Exception {
        Path overlay = Files.createTempDirectory("cont-overlay");
        Path enPack = overlay.resolve("packs/en");
        Path arPack = overlay.resolve("packs/ar");
        Files.createDirectories(enPack);
        Files.createDirectories(arPack);
        Files.writeString(enPack.resolve("continuation-lexicon.yaml"), """
                next-multiword-phrases: ["bring more"]
                """);
        Files.writeString(arPack.resolve("continuation-lexicon.yaml"), """
                next-multiword-phrases: ["هات غيرهم"]
                """);
        LocaleRegistry reg = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION, overlay.toUri().toString()),
                "en", List.of("en", "ar"));
        ContinuationIntentClassifier custom = new ContinuationIntentClassifier(LanguagePacks.load(reg), buildModel());
        assertThat(custom.classify("bring more").action()).isEqualTo(ContinuationAction.NEXT_PAGE);
        assertThat(custom.classify("هات غيرهم").action()).isEqualTo(ContinuationAction.NEXT_PAGE);
    }

    @Test
    void multiwordSchemaSynonymsDoNotPoisonGrammarTokensAndPoliteBackoffWorks() {
        SemanticTable customers = new SemanticTable("customers", "Customers",
                List.of("all active customers", "first order", "الصفحة الرئيسية", "كل الطلبات"), List.of(),
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null)), List.of());
        SemanticBusinessTerm month = new SemanticBusinessTerm("employee of the month", List.of(), "Top employee");
        SemanticModel richModel = new SemanticModel(1, "shop", "postgresql", List.of(customers), List.of(),
                List.of(month), new SemanticSettings(50, 500));
        ContinuationIntentClassifier rich = new ContinuationIntentClassifier(LanguagePacks.loadDefault(), richModel);

        // Grammar words shared with multi-word synonyms remain valid continuations
        assertThat(rich.classify("show all").action()).isEqualTo(ContinuationAction.SHOW_ALL);
        assertThat(rich.classify("first page").action()).isEqualTo(ContinuationAction.GOTO_PAGE);
        assertThat(rich.classify("all of the results").action()).isEqualTo(ContinuationAction.SHOW_ALL);
        assertThat(rich.classify("كل النتائج").action()).isEqualTo(ContinuationAction.SHOW_ALL);
        assertThat(rich.classify("الصفحة ٣").action()).isEqualTo(ContinuationAction.GOTO_PAGE);

        // Multi-word schema phrases themselves still route to the LLM planner
        assertThat(rich.classify("all active customers").action()).isEqualTo(ContinuationAction.NONE);
        assertThat(rich.classify("show more customers").action()).isEqualTo(ContinuationAction.NONE);
        assertThat(rich.classify("كل الطلبات").action()).isEqualTo(ContinuationAction.NONE);
        assertThat(rich.classify("الصفحة الرئيسية").action()).isEqualTo(ContinuationAction.NONE);

        // Polite multi-word commands where preamble words overlap phrase starters
        assertThat(rich.classify("please keep going").action()).isEqualTo(ContinuationAction.NEXT_PAGE);
        assertThat(rich.classify("can you go on").action()).isEqualTo(ContinuationAction.NEXT_PAGE);
        assertThat(rich.classify("can you go on please").action()).isEqualTo(ContinuationAction.NEXT_PAGE);
        ContinuationIntent arFirst = rich.classify("لو سمحت من البداية");
        assertThat(arFirst.action()).isEqualTo(ContinuationAction.GOTO_PAGE);
        assertThat(arFirst.targetPage()).isEqualTo(1);

        // NEXT_N with zero is classified as NEXT_N(0) so ContinuationService returns deterministic invalid-number
        // notice
        ContinuationIntent nextZero = rich.classify("next 0");
        assertThat(nextZero.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(nextZero.requestedCount()).isZero();
        ContinuationIntent zeroMore = rich.classify("0 more");
        assertThat(zeroMore.action()).isEqualTo(ContinuationAction.NEXT_N);
        assertThat(zeroMore.requestedCount()).isZero();
        assertThat(rich.classify("next 200000").action()).isEqualTo(ContinuationAction.NONE);
    }

    private static SemanticModel buildModel() {
        SemanticTable orders = new SemanticTable("orders", "Orders", List.of("sales", "الطلبات"), List.of(),
                List.of(new SemanticColumn("id", "integer", true, "ID", null, null, null),
                        new SemanticColumn("status", "string", false, "Status", null, null, null)),
                List.of());
        SemanticBusinessTerm vip = new SemanticBusinessTerm("vip", List.of("كبار_العملاء"), "VIP customers");
        return new SemanticModel(1, "shop", "postgresql", List.of(orders), List.of(), List.of(vip),
                new SemanticSettings(50, 500));
    }
}
