package io.github.nabehhq.nabeh.autoconfigure;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.github.nabehhq.nabeh.cache.RedisNabehQueryCache;
import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.persistence.NabehRedisClientHolder;
import io.github.nabehhq.nabeh.persistence.NabehRedisConnectionProvider;
import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import redis.clients.jedis.RedisClient;
import tools.jackson.databind.ObjectMapper;

@AutoConfiguration(before = NabehAutoConfiguration.class, afterName = {
        "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration" })
@ConditionalOnClass(name = { "org.springframework.ai.vectorstore.redis.RedisVectorStore",
        "redis.clients.jedis.RedisClient", "org.springframework.data.redis.core.StringRedisTemplate" })
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.cache", name = "store", havingValue = "redis")
@EnableConfigurationProperties(NabehProperties.class)
public class NabehRedisQueryCacheAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NabehRedisConnectionProvider nabehRedisQueryCacheConnectionProvider(NabehProperties properties,
            ListableBeanFactory beanFactory) {
        return new NabehRedisConnectionProvider(properties, beanFactory);
    }

    @Bean
    @ConditionalOnMissingBean
    public NabehRedisClientHolder nabehRedisQueryCacheClientHolder(NabehProperties properties,
            ObjectProvider<RedisClient> redisClients, ObjectProvider<RedisConnectionFactory> redisConnectionFactories) {
        return new NabehRedisClientHolder(properties, redisClients.getIfAvailable(),
                redisConnectionFactories.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(NabehQueryCache.class)
    public NabehQueryCache nabehRedisQueryCache(NabehProperties properties,
            NabehRedisConnectionProvider connectionProvider, NabehRedisClientHolder clientHolder,
            ObjectProvider<EmbeddingModel> embeddingModelProvider, ObjectProvider<ObjectMapper> objectMapperProvider) {
        if (beanExists(connectionProvider, "nabehQueryCache")) {
            throw new NabehStoreConfigurationException(
                    "nabeh.cache.store=redis conflicts with an existing NabehQueryCache bean; remove the bean or use store=memory");
        }

        StringRedisTemplate template = connectionProvider.template();
        RedisClient client = clientHolder.client();
        EmbeddingModel embeddingModel = embeddingModelProvider.getIfAvailable();
        ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(() -> new ObjectMapper());

        var cacheProps = properties.getCache();
        boolean semanticEnabled = cacheProps.getSemantic() != null && cacheProps.getSemantic().isEnabled();
        if (semanticEnabled && embeddingModel == null) {
            throw new NabehStoreConfigurationException(
                    "nabeh.cache.store=redis with semantic caching enabled requires an EmbeddingModel. "
                            + "Provide one or set nabeh.cache.semantic.enabled=false");
        }
        if (semanticEnabled) {
            try {
                Class.forName("org.springframework.ai.vectorstore.redis.RedisVectorStore");
            } catch (ClassNotFoundException ex) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.store=redis with semantic caching enabled requires spring-ai-redis-store on the classpath.",
                        ex);
            }
        }

        return new RedisNabehQueryCache(template, client, embeddingModel, cacheProps.getRedis().getIndex(),
                cacheProps.getRedis().getPrefix(), cacheProps.getExpireAfter(), semanticEnabled,
                cacheProps.getSemantic() == null ? 0.95 : cacheProps.getSemantic().getSimilarityThreshold(),
                objectMapper);
    }

    private boolean beanExists(NabehRedisConnectionProvider connectionProvider, String beanName) {
        // We can't easily tell from here; rely on @ConditionalOnMissingBean
        return false;
    }
}
