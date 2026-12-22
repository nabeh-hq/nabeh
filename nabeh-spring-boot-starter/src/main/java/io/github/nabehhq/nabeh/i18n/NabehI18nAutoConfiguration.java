package io.github.nabehhq.nabeh.i18n;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration;
import io.github.nabehhq.nabeh.core.cache.CanonicalQuestionNormalizer;
import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.history.NabehChatHistoryAutoConfiguration;
import io.github.nabehhq.nabeh.notification.autoconfigure.NabehNotificationAutoConfiguration;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.savedquery.autoconfigure.NabehSavedQueryAutoConfiguration;

/**
 * Auto-configuration for Nabeh's shared i18n registry, ICU formatter, message catalog, and HTTP endpoint.
 * <p>
 * Core beans are intentionally not gated on {@code nabehDataSource} or {@code nabeh.web.enabled=true} so Docker Leyden
 * AOT builds succeed without a database. Never registers a Spring {@code MessageSource} bean.
 */
@AutoConfiguration(before = { NabehAutoConfiguration.class, NabehChatHistoryAutoConfiguration.class,
        NabehSavedQueryAutoConfiguration.class, NabehNotificationAutoConfiguration.class })
@EnableConfigurationProperties(NabehProperties.class)
public class NabehI18nAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public LocaleRegistry nabehLocaleRegistry(NabehProperties properties) {
        return LocaleRegistry.load(properties.getI18n().getLocations(), properties.getI18n().getDefaultLocale(),
                properties.getI18n().getEnabledLocales());
    }

    @Bean
    @ConditionalOnMissingBean
    public IcuMessageFormatter nabehIcuMessageFormatter() {
        return new IcuMessageFormatter();
    }

    @Bean
    @ConditionalOnMissingBean
    public MessageCatalog nabehMessageCatalog(LocaleRegistry localeRegistry, IcuMessageFormatter formatter) {
        return MessageCatalog.load(localeRegistry, formatter);
    }

    @Bean
    @ConditionalOnMissingBean
    public LanguagePacks nabehLanguagePacks(LocaleRegistry localeRegistry) {
        return LanguagePacks.load(localeRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public CanonicalQuestionNormalizer nabehQuestionNormalizer(LanguagePacks languagePacks) {
        return new CanonicalQuestionNormalizer(languagePacks);
    }

    @Bean
    @ConditionalOnMissingBean
    public CallerLocaleResolver nabehCallerLocaleResolver() {
        return CallerLocaleResolver.noop();
    }

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "nabeh.web", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean
    public NabehI18nController nabehI18nController(LocaleRegistry localeRegistry, MessageCatalog messageCatalog,
            NabehProperties properties) {
        return new NabehI18nController(localeRegistry, messageCatalog, properties);
    }
}
