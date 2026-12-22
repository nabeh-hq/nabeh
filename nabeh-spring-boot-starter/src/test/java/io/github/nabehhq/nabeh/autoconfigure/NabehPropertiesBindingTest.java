package io.github.nabehhq.nabeh.autoconfigure;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.NabehStoreType;

import static org.assertj.core.api.Assertions.assertThat;

class NabehPropertiesBindingTest {

    @Test
    void bindsScalarStoreSelectorsAndNestedOptions() {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of("nabeh.memory.store", "jdbc",
                "nabeh.persistence.jdbc.url", "jdbc:h2:mem:persistence", "nabeh.persistence.jdbc.maximum-pool-size",
                "4", "nabeh.persistence.redis.port", "6380", "nabeh.schema-linking.store", "redis",
                "nabeh.schema-linking.redis.index", "custom-index", "nabeh.schema-linking.redis.prefix", "custom:",
                "nabeh.schema-linking.initialize-schema", "false"));

        NabehProperties properties = new Binder(source).bind("nabeh", NabehProperties.class).get();

        assertThat(properties.getMemory().getStore()).isEqualTo(NabehStoreType.JDBC);
        assertThat(properties.getPersistence().getJdbc().getUrl()).isEqualTo("jdbc:h2:mem:persistence");
        assertThat(properties.getPersistence().getJdbc().getMaximumPoolSize()).isEqualTo(4);
        assertThat(properties.getPersistence().getRedis().getPort()).isEqualTo(6380);

        assertThat(properties.getSchemaLinking().getStore()).isEqualTo(NabehStoreType.REDIS);
        assertThat(properties.getSchemaLinking().getRedis().getIndex()).isEqualTo("custom-index");
        assertThat(properties.getSchemaLinking().getRedis().getPrefix()).isEqualTo("custom:");
        assertThat(properties.getSchemaLinking().isInitializeSchema()).isFalse();
    }

    @Test
    void bindsFeedbackStoreSelector() {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(
                Map.of("nabeh.feedback.store", "redis", "nabeh.feedback.max-entries", "50"));

        NabehProperties properties = new Binder(source).bind("nabeh", NabehProperties.class).get();

        assertThat(properties.getFeedback().getStore()).isEqualTo(NabehStoreType.REDIS);
        assertThat(properties.getFeedback().getMaxEntries()).isEqualTo(50);
    }

    @Test
    void defaultsToMemoryStores() {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of()));
        NabehProperties properties = binder.bind("nabeh", NabehProperties.class).orElseGet(NabehProperties::new);

        assertThat(properties.getMemory().getStore()).isEqualTo(NabehStoreType.MEMORY);
        assertThat(properties.getFeedback().getStore()).isEqualTo(NabehStoreType.MEMORY);
        assertThat(properties.getSchemaLinking().getStore()).isEqualTo(NabehStoreType.MEMORY);
        assertThat(properties.getSchemaLinking().getJdbc().getTable()).isEqualTo("nabeh_schema_index");
        assertThat(properties.getSchemaLinking().getRedis().getIndex()).isEqualTo("nabeh-schema");
        assertThat(properties.getSchemaLinking().getRedis().getPrefix()).isEqualTo("nabeh:schema:");
        assertThat(properties.getSchemaLinking().isInitializeSchema()).isTrue();
        assertThat(properties.getPersistence().getJdbc().getMaximumPoolSize()).isEqualTo(2);
        assertThat(properties.getGuard().isDmlIntentCheckEnabled()).isTrue();
        assertThat(properties.getI18n().getDefaultLocale()).isEqualTo("en");
        assertThat(properties.getI18n().getLocations()).containsExactly("classpath:nabeh/i18n/");
    }
}
