package io.github.nabehhq.nabeh.i18n;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NabehI18nControllerTest {

    @Test
    void servesLocalesMessagesETag304AndRejectsUnknownOrTraversalTags(@TempDir Path tempDir) throws Exception {
        Path msgDir = tempDir.resolve("messages");
        Files.createDirectories(msgDir);
        Files.writeString(msgDir.resolve("en.json"), """
                { "common": { "signOut": "Log out (override)" } }
                """);

        LocaleRegistry registry = LocaleRegistry.load(
                List.of(LocaleRegistry.DEFAULT_LOCATION, "file:" + tempDir.toAbsolutePath()), "en",
                List.of("en", "ar"));
        MessageCatalog catalog = MessageCatalog.load(registry, new IcuMessageFormatter());
        NabehI18nController controller = new NabehI18nController(registry, catalog, new NabehProperties());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        MvcResult localesRes = mvc.perform(get("/nabeh/api/i18n/locales")).andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultLocale").value("en")).andExpect(jsonPath("$.locales[0].tag").value("en"))
                .andExpect(jsonPath("$.locales[1].direction").value("rtl")).andReturn();
        String eTag = localesRes.getResponse().getHeader(HttpHeaders.ETAG);
        mvc.perform(get("/nabeh/api/i18n/locales").header(HttpHeaders.IF_NONE_MATCH, eTag))
                .andExpect(status().isNotModified());

        mvc.perform(get("/nabeh/api/i18n/messages/en")).andExpect(status().isOk())
                .andExpect(jsonPath("$.common.signOut").value("Log out (override)"));
        mvc.perform(get("/nabeh/api/i18n/messages/ar")).andExpect(status().isOk())
                .andExpect(jsonPath("$.common.signOut").value("تسجيل الخروج"));

        mvc.perform(get("/nabeh/api/i18n/messages/ja")).andExpect(status().isNotFound());
        mvc.perform(get("/nabeh/api/i18n/messages/..%2Far")).andExpect(status().isNotFound());
    }
}
