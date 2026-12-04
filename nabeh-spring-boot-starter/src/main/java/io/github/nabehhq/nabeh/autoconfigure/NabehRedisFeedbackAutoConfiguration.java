package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.persistence.NabehRedisConnectionProvider;
import io.github.nabehhq.nabeh.persistence.RedisNabehFeedbackRepository;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis feedback repository, selected with {@code nabeh.feedback.store=redis}.
 */
@AutoConfiguration(before = NabehAutoConfiguration.class, afterName = {
        "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration" })
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.feedback", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.feedback", name = "store", havingValue = "redis")
@EnableConfigurationProperties(NabehProperties.class)
public class NabehRedisFeedbackAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NabehRedisConnectionProvider nabehRedisFeedbackConnectionProvider(NabehProperties properties,
            ListableBeanFactory beanFactory) {
        return new NabehRedisConnectionProvider(properties, beanFactory);
    }

    @Bean
    @ConditionalOnMissingBean(NabehFeedbackRepository.class)
    public NabehFeedbackRepository nabehRedisFeedbackRepository(NabehProperties properties,
            NabehRedisConnectionProvider connectionProvider, ObjectProvider<JsonMapper> jsonMapperProvider) {
        JsonMapper jsonMapper = jsonMapperProvider.getIfAvailable(() -> JsonMapper.builder().build());
        return new RedisNabehFeedbackRepository(connectionProvider.template(), jsonMapper,
                properties.getFeedback().getMaxEntries());
    }
}
