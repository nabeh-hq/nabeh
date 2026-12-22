package io.github.nabehhq.nabeh.i18n;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.ibm.icu.text.MessageFormat;

import io.github.nabehhq.nabeh.core.i18n.LocaleDefinition;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;

import static org.assertj.core.api.Assertions.assertThat;

class MessageCatalogParityTest {

    @Test
    void allMessageFilesDeclaredInLocalesJsonHaveParityAndValidIcuSyntax() throws Exception {
        LocaleRegistry registry = LocaleRegistry.loadDefault();
        IcuMessageFormatter formatter = new IcuMessageFormatter();
        MessageCatalog catalog = MessageCatalog.load(registry, formatter);

        Path messagesDir = Path.of("../nabeh-core/src/main/resources/nabeh/i18n/messages");
        if (Files.isDirectory(messagesDir)) {
            try (Stream<Path> files = Files.list(messagesDir)) {
                files.filter(p -> p.toString().endsWith(".json")).forEach(path -> {
                    String name = path.getFileName().toString();
                    String tag = name.substring(0, name.length() - ".json".length());
                    assertThat(registry.allLocalesByTag())
                            .as("Undeclared catalog file %s missing from locales.json", name).containsKey(tag);
                });
            }
        }

        Map<String, String> en = catalog.rawMessages("en");
        assertThat(en).isNotEmpty();

        for (LocaleDefinition def : registry.enabledLocales()) {
            Map<String, String> current = catalog.rawMessages(def.tag());
            assertThat(current.keySet()).as("Key parity for locale '%s'", def.tag())
                    .containsExactlyInAnyOrderElementsOf(en.keySet());

            for (Map.Entry<String, String> entry : current.entrySet()) {
                MessageFormat compiled = formatter.compile(entry.getValue(), def.formatLocale(), def.tag());
                Set<String> argNames = compiled.getArgumentNames();
                if (!"en".equals(def.tag())) {
                    MessageFormat enCompiled = formatter.compile(en.get(entry.getKey()), "en-GB", "en");
                    assertThat(argNames)
                            .as("ICU placeholder parity for locale='%s' key='%s'", def.tag(), entry.getKey())
                            .containsExactlyInAnyOrderElementsOf(enCompiled.getArgumentNames());
                }
            }
        }
    }
}
