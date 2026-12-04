package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.persistence.NabehRedisConnectionProvider;
import io.github.nabehhq.nabeh.persistence.RedisPaginationCursorStore;
import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * Redis-backed {@link PaginationCursorStore} auto-configuration when {@code nabeh.continuation.store=redis} or
 * {@code nabeh.continuation.store=auto} with {@code nabeh.memory.store=redis}.
 */
@AutoConfiguration(before = { NabehPersistenceAutoConfiguration.class, NabehAutoConfiguration.class }, afterName = {
        "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration" })
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.continuation", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnExpression("'${nabeh.continuation.store:auto}'.trim().equalsIgnoreCase('redis') "
        + "|| ('${nabeh.continuation.store:auto}'.trim().equalsIgnoreCase('auto') "
        + "&& '${nabeh.memory.store:memory}'.trim().equalsIgnoreCase('redis'))")
@EnableConfigurationProperties(NabehProperties.class)
public class NabehRedisContinuationAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NabehRedisConnectionProvider nabehRedisContinuationConnectionProvider(NabehProperties properties,
            ListableBeanFactory beanFactory) {
        return new NabehRedisConnectionProvider(properties, beanFactory);
    }

    @Bean
    @ConditionalOnMissingBean(PaginationCursorStore.class)
    public PaginationCursorStore nabehRedisPaginationCursorStore(NabehRedisConnectionProvider connectionProvider) {
        return new RedisPaginationCursorStore(connectionProvider.template());
    }
}
