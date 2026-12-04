package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.persistence.NabehRedisConnectionProvider;
import io.github.nabehhq.nabeh.persistence.RedisNabehConversationMemory;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis conversation memory, selected with {@code nabeh.memory.store=redis}.
 */
@AutoConfiguration(before = NabehAutoConfiguration.class, afterName = {
        "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration" })
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.memory", name = "store", havingValue = "redis")
@EnableConfigurationProperties(NabehProperties.class)
public class NabehRedisMemoryAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NabehRedisConnectionProvider nabehRedisConnectionProvider(NabehProperties properties,
            ListableBeanFactory beanFactory) {
        return new NabehRedisConnectionProvider(properties, beanFactory);
    }

    @Bean
    @ConditionalOnMissingBean(NabehConversationMemory.class)
    public NabehConversationMemory nabehRedisConversationMemory(NabehProperties properties,
            NabehRedisConnectionProvider connectionProvider, ObjectProvider<JsonMapper> jsonMapperProvider) {
        JsonMapper jsonMapper = jsonMapperProvider.getIfAvailable(() -> JsonMapper.builder().build());
        return new RedisNabehConversationMemory(connectionProvider.template(), jsonMapper,
                properties.getMemory().getMaxTurns(), properties.getMemory().getExpireAfter());
    }
}
