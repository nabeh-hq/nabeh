package io.github.nabehhq.nabeh.core.i18n;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocaleRegistryTest {

    @Test
    void loadsBuiltInEnglishAndArabicLocales() {
        LocaleRegistry registry = LocaleRegistry.loadDefault();
        assertThat(registry.defaultLocale()).isEqualTo("en");
        assertThat(registry.enabledTags()).containsExactly("en", "ar");

        LocaleDefinition en = registry.resolve("en");
        assertThat(en.direction()).isEqualTo(TextDirection.LTR);
        assertThat(en.formatLocale()).isEqualTo("en-GB");

        LocaleDefinition ar = registry.resolve("ar");
        assertThat(ar.direction()).isEqualTo(TextDirection.RTL);
        assertThat(ar.nativeName()).isEqualTo("العربية");
    }

    @Test
    void normalizeTagHandlesUnderscoresCaseAndRejectsBlankOrUnd() {
        assertThat(LocaleRegistry.normalizeTag("en_US")).isEqualTo("en-US");
        assertThat(LocaleRegistry.normalizeTag("  ar_eg  ")).isEqualTo("ar-EG");
        assertThat(LocaleRegistry.normalizeTag("zh_Hans_CN")).isEqualTo("zh-Hans-CN");
        assertThat(LocaleRegistry.normalizeTag("AR")).isEqualTo("ar");
        assertThat(LocaleRegistry.normalizeTag(null)).isNull();
        assertThat(LocaleRegistry.normalizeTag("   ")).isNull();
        assertThat(LocaleRegistry.normalizeTag("und")).isNull();
    }

    @Test
    void normalizeEnabledTagRejectsUnknownDisabledAndOverlongTags() {
        LocaleRegistry registry = LocaleRegistry.load(List.of(LocaleRegistry.DEFAULT_LOCATION), "en", List.of("ar"));
        assertThat(registry.enabledTags()).containsExactly("ar");
        assertThat(registry.normalizeEnabledTag("ar")).isEqualTo("ar");
        assertThat(registry.normalizeEnabledTag("en")).isNull();
        assertThat(registry.normalizeEnabledTag("ja")).isNull();
        assertThat(registry.normalizeEnabledTag("x".repeat(17))).isNull();
        // Registered fallback locales remain accessible internally
        assertThat(registry.allLocalesByTag()).containsKeys("en", "ar");
    }

    @Test
    void resolvesRegionalSubtagsAndFallbackChain() {
        LocaleRegistry registry = LocaleRegistry.loadDefault();
        assertThat(registry.resolveEnabledTag("ar-EG")).isEqualTo("ar");
        assertThat(registry.resolveEnabledTag("en-US")).isEqualTo("en");
        assertThat(registry.resolveEnabledTag("fr-CA")).isNull();
        assertThat(registry.fallbackChain("ar-EG")).containsExactly("ar-EG", "ar", "en");
        assertThat(registry.fallbackChain("fr-CA")).containsExactly("fr-CA", "fr", "en");
    }

    @Test
    void deepMergesOverridesAndRequiresDirectionOnNewLocales(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("locales.json"),
                """
                        {
                          "locales": [
                            { "tag": "ar", "nativeName": "العربية الفصحى" },
                            { "tag": "fr", "englishName": "French", "nativeName": "Français", "direction": "ltr", "formatLocale": "fr-FR" }
                          ]
                        }
                        """);
        LocaleRegistry merged = LocaleRegistry
                .load(List.of(LocaleRegistry.DEFAULT_LOCATION, "file:" + tempDir.toAbsolutePath()), null, List.of());
        assertThat(merged.resolve("ar").nativeName()).isEqualTo("العربية الفصحى");
        assertThat(merged.resolve("ar").direction()).isEqualTo(TextDirection.RTL);
        assertThat(merged.resolve("fr").formatLocale()).isEqualTo("fr-FR");
        assertThat(merged.enabledTags()).containsExactly("en", "ar", "fr");

        Path badDir = tempDir.resolve("bad");
        Files.createDirectories(badDir);
        Files.writeString(badDir.resolve("locales.json"), """
                {
                  "locales": [
                    { "tag": "de", "englishName": "German", "nativeName": "Deutsch" }
                  ]
                }
                """);
        assertThatThrownBy(() -> LocaleRegistry
                .load(List.of(LocaleRegistry.DEFAULT_LOCATION, "file:" + badDir.toAbsolutePath()), null, List.of()))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("direction");
    }
}
