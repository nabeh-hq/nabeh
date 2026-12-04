package io.github.nabehhq.nabeh.persistence;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.util.ClassUtils;

import io.github.nabehhq.nabeh.core.cache.NabehQueryCache;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.core.feedback.NabehFeedbackRepository;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.properties.Cache;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.NabehStoreType;
import io.github.nabehhq.nabeh.properties.SchemaLinking;

/**
 * Fails startup for store selections that cannot be honoured or that conflict with host beans.
 */
public class NabehPersistenceValidator implements SmartInitializingSingleton {

    static final String SCHEMA_VECTOR_STORE_BEAN = "nabehSchemaVectorStore";

    private final ApplicationContext applicationContext;
    private final NabehProperties properties;

    public NabehPersistenceValidator(ApplicationContext applicationContext, NabehProperties properties) {
        this.applicationContext = applicationContext;
        this.properties = properties;
    }

    @Override
    public void afterSingletonsInstantiated() {
        validateMemoryStore();
        validateFeedbackStore();
        validateSchemaStore();
        validateQueryCache();
        validateContinuationStore();
    }

    private void validateMemoryStore() {
        NabehStoreType store = properties.getMemory().getStore();
        if (!properties.getMemory().isEnabled() || store == NabehStoreType.MEMORY) {
            return;
        }
        if (store == NabehStoreType.REDIS) {
            requireClass("org.springframework.data.redis.core.StringRedisTemplate",
                    "org.springframework.boot:spring-boot-starter-data-redis", "nabeh.memory.store=redis");
            requireClass("org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory",
                    "org.springframework.boot:spring-boot-starter-data-redis", "nabeh.memory.store=redis");
        }

        for (String beanName : applicationContext.getBeanNamesForType(NabehConversationMemory.class)) {
            Object bean = applicationContext.getBean(beanName);
            if (!(bean instanceof JdbcNabehConversationMemory) && !(bean instanceof RedisNabehConversationMemory)) {
                throw new NabehStoreConfigurationException("nabeh.memory.store=" + store.name().toLowerCase()
                        + " conflicts with the custom NabehConversationMemory bean '" + beanName + "' ("
                        + bean.getClass().getName() + "). Remove the bean or remove the store setting.");
            }
        }
    }

    private void validateFeedbackStore() {
        NabehStoreType store = properties.getFeedback().getStore();
        if (!properties.getFeedback().isEnabled() || store == NabehStoreType.MEMORY) {
            return;
        }
        if (store == NabehStoreType.REDIS) {
            requireClass("org.springframework.data.redis.core.StringRedisTemplate",
                    "org.springframework.boot:spring-boot-starter-data-redis", "nabeh.feedback.store=redis");
            requireClass("org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory",
                    "org.springframework.boot:spring-boot-starter-data-redis", "nabeh.feedback.store=redis");
        }

        for (String beanName : applicationContext.getBeanNamesForType(NabehFeedbackRepository.class)) {
            Object bean = applicationContext.getBean(beanName);
            if (!(bean instanceof JdbcNabehFeedbackRepository) && !(bean instanceof RedisNabehFeedbackRepository)) {
                throw new NabehStoreConfigurationException("nabeh.feedback.store=" + store.name().toLowerCase()
                        + " conflicts with the custom NabehFeedbackRepository bean '" + beanName + "' ("
                        + bean.getClass().getName() + "). Remove the bean or remove the store setting.");
            }
        }
    }

    private void validateSchemaStore() {
        NabehStoreType store = properties.getSchemaLinking().getStore();
        if (!properties.getSchemaLinking().isEnabled() || store == NabehStoreType.MEMORY) {
            return;
        }
        String mode = properties.getSchemaLinking().getMode();
        if ("never".equalsIgnoreCase(mode)) {
            return;
        }
        if (store == NabehStoreType.JDBC) {
            requireClass("org.springframework.ai.vectorstore.pgvector.PgVectorStore",
                    "org.springframework.ai:spring-ai-pgvector-store", "nabeh.schema-linking.store=jdbc");
        }
        if (store == NabehStoreType.REDIS) {
            requireClass("org.springframework.ai.vectorstore.redis.RedisVectorStore",
                    "org.springframework.ai:spring-ai-redis-store", "nabeh.schema-linking.store=redis");
            requireClass("redis.clients.jedis.RedisClient",
                    "redis.clients:jedis (provided by org.springframework.ai:spring-ai-redis-store)",
                    "nabeh.schema-linking.store=redis");
        }
        if (!applicationContext.containsBean(SCHEMA_VECTOR_STORE_BEAN)) {
            return;
        }
        Object vectorStore = applicationContext.getBean(SCHEMA_VECTOR_STORE_BEAN);
        String actual = NabehPersistenceDataSources.storeTypeName(vectorStore);
        String expected = store == NabehStoreType.JDBC ? "jdbc" : "redis";
        if (!expected.equals(actual)) {
            throw new NabehStoreConfigurationException("nabeh.schema-linking.store=" + expected
                    + " conflicts with the custom '" + SCHEMA_VECTOR_STORE_BEAN + "' bean ("
                    + vectorStore.getClass().getName() + "). Remove the bean or remove the store setting.");
        }

        // Check table/index collisions between schema and cache
        Cache cache = properties.getCache();
        SchemaLinking schemaLinking = properties.getSchemaLinking();
        if (cache != null && cache.getStore() != null && cache.getStore() == NabehStoreType.JDBC) {
            if (schemaLinking.getJdbc().getTable() != null && cache.getJdbc().getTable() != null
                    && schemaLinking.getJdbc().getTable().equals(cache.getJdbc().getTable())) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.jdbc.table equals nabeh.schema-linking.jdbc.table: " + cache.getJdbc().getTable());
            }
            if (schemaLinking.getJdbc().getTable() != null && cache.getJdbc().getEntryTable() != null
                    && schemaLinking.getJdbc().getTable().equals(cache.getJdbc().getEntryTable())) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.jdbc.entry-table equals nabeh.schema-linking.jdbc.table: "
                                + cache.getJdbc().getEntryTable());
            }
        }
        if (cache != null && cache.getStore() != null && cache.getStore() == NabehStoreType.REDIS) {
            if (schemaLinking.getRedis().getIndex() != null && cache.getRedis().getIndex() != null
                    && schemaLinking.getRedis().getIndex().equals(cache.getRedis().getIndex())) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.redis.index equals nabeh.schema-linking.redis.index: "
                                + cache.getRedis().getIndex());
            }
            if (schemaLinking.getRedis().getPrefix() != null && cache.getRedis().getPrefix() != null
                    && schemaLinking.getRedis().getPrefix().equals(cache.getRedis().getPrefix())) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.redis.prefix equals nabeh.schema-linking.redis.prefix: "
                                + cache.getRedis().getPrefix());
            }
        }
    }

    private void validateQueryCache() {
        if (!properties.getCache().isEnabled()) {
            return;
        }
        NabehStoreType store = properties.getCache().getStore();
        if (store == NabehStoreType.REDIS) {
            requireClass("org.springframework.data.redis.core.StringRedisTemplate",
                    "org.springframework.boot:spring-boot-starter-data-redis", "nabeh.cache.store=redis");
            requireClass("org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory",
                    "org.springframework.boot:spring-boot-starter-data-redis", "nabeh.cache.store=redis");
            if (properties.getCache().getSemantic() != null && properties.getCache().getSemantic().isEnabled()) {
                requireClass("org.springframework.ai.vectorstore.redis.RedisVectorStore",
                        "org.springframework.ai:spring-ai-redis-store", "nabeh.cache.store=redis");
                requireClass("redis.clients.jedis.RedisClient",
                        "redis.clients:jedis (provided by org.springframework.ai:spring-ai-redis-store)",
                        "nabeh.cache.store=redis");
            }
        }
        if (store == NabehStoreType.JDBC) {
            if (properties.getCache().getSemantic() != null && properties.getCache().getSemantic().isEnabled()) {
                requireClass("org.springframework.ai.vectorstore.pgvector.PgVectorStore",
                        "org.springframework.ai:spring-ai-pgvector-store", "nabeh.cache.store=jdbc");
            }
        }

        // Check for conflicting user NabehQueryCache bean
        for (String beanName : applicationContext.getBeanNamesForType(NabehQueryCache.class)) {
            Object bean = applicationContext.getBean(beanName);
            String className = bean.getClass().getName();
            // If it's our own implementations or the memory one created by us, fine
            if (className.contains("SemanticNabehQueryCache") || className.contains("InMemoryNabehQueryCache")
                    || className.contains("RedisNabehQueryCache") || className.contains("PgVectorNabehQueryCache")) {
                continue;
            }
            if (store == NabehStoreType.MEMORY) {
                // store=memory plus custom bean is allowed? D12 says "store=memory plus that bean keeps
                // @ConditionalOnMissingBean" - so custom bean would win; but we need to be careful
                // The requirement says "Explicit `store=redis` or `store=jdbc` plus a user `NabehQueryCache` bean fails
                // startup. `store=memory` plus that bean keeps `@ConditionalOnMissingBean`."
                continue;
            } else {
                throw new NabehStoreConfigurationException("nabeh.cache.store=" + store.name().toLowerCase()
                        + " conflicts with the custom NabehQueryCache bean '" + beanName + "' (" + className
                        + "). Remove the bean or remove the store setting.");
            }
        }

        // Additional checks for collisions
        if (store == NabehStoreType.JDBC) {
            String vtable = properties.getCache().getJdbc().getTable();
            String etable = properties.getCache().getJdbc().getEntryTable();
            String stable = properties.getSchemaLinking().getJdbc().getTable();
            if (stable != null && (stable.equals(vtable) || stable.equals(etable))) {
                throw new NabehStoreConfigurationException("Cache table equals schema index table: " + stable);
            }
        }
        if (store == NabehStoreType.REDIS) {
            String idx = properties.getCache().getRedis().getIndex();
            String pfx = properties.getCache().getRedis().getPrefix();
            String sidx = properties.getSchemaLinking().getRedis().getIndex();
            String spfx = properties.getSchemaLinking().getRedis().getPrefix();
            if (sidx != null && sidx.equals(idx)) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.redis.index equals nabeh.schema-linking.redis.index: " + idx);
            }
            if (spfx != null && spfx.equals(pfx)) {
                throw new NabehStoreConfigurationException(
                        "nabeh.cache.redis.prefix equals nabeh.schema-linking.redis.prefix: " + pfx);
            }
        }
    }

    private void validateContinuationStore() {
        if (!properties.getContinuation().isEnabled()) {
            return;
        }
        String raw = properties.getContinuation().getStore();
        String normalized = raw == null || raw.isBlank() ? "auto" : raw.trim().toLowerCase();
        NabehStoreType effective = switch (normalized) {
            case "auto" -> properties.getMemory().getStore();
            case "memory" -> NabehStoreType.MEMORY;
            case "jdbc" -> NabehStoreType.JDBC;
            case "redis" -> NabehStoreType.REDIS;
            default -> throw new NabehStoreConfigurationException(
                    "Unsupported nabeh.continuation.store='" + raw + "' (expected auto, memory, jdbc, or redis).");
        };
        if (effective == NabehStoreType.MEMORY) {
            return;
        }
        if (effective == NabehStoreType.REDIS) {
            requireClass("org.springframework.data.redis.core.StringRedisTemplate",
                    "org.springframework.boot:spring-boot-starter-data-redis",
                    "nabeh.continuation.store=" + normalized);
            requireClass("org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory",
                    "org.springframework.boot:spring-boot-starter-data-redis",
                    "nabeh.continuation.store=" + normalized);
        }
        if ("jdbc".equals(normalized) || "redis".equals(normalized)) {
            for (String beanName : applicationContext.getBeanNamesForType(PaginationCursorStore.class)) {
                Object bean = applicationContext.getBean(beanName);
                String className = bean.getClass().getName();
                if (!className.contains("JdbcPaginationCursorStore")
                        && !className.contains("RedisPaginationCursorStore")
                        && !className.contains("InMemoryPaginationCursorStore")) {
                    throw new NabehStoreConfigurationException("nabeh.continuation.store=" + normalized
                            + " conflicts with the custom PaginationCursorStore bean '" + beanName + "' (" + className
                            + "). Remove the bean or remove the store setting.");
                }
            }
        }
    }

    private void requireClass(String className, String artifact, String property) {
        if (!ClassUtils.isPresent(className, applicationContext.getClassLoader())) {
            throw new NabehStoreConfigurationException(
                    property + " requires " + artifact + " on the classpath (missing " + className + ").");
        }
    }
}
