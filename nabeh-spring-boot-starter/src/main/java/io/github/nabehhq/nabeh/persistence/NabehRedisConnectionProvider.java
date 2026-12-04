package io.github.nabehhq.nabeh.persistence;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.ClassUtils;

import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * Resolves a {@link RedisConnectionFactory} for conversation memory and builds a {@link StringRedisTemplate} on it.
 * <p>
 * Resolution order: a host bean named {@code nabehPersistenceRedisConnectionFactory}, the application's single or
 * {@code @Primary} RedisConnectionFactory, then {@code nabeh.persistence.redis.*}.
 */
public class NabehRedisConnectionProvider implements DisposableBean {

    public static final String REDIS_FACTORY_BEAN = "nabehPersistenceRedisConnectionFactory";

    private final NabehProperties properties;
    private final ListableBeanFactory beanFactory;
    private final Object lock = new Object();

    private @Nullable RedisConnectionFactory factory;
    private boolean ownedFactory;
    private @Nullable StringRedisTemplate template;

    public NabehRedisConnectionProvider(NabehProperties properties, ListableBeanFactory beanFactory) {
        this.properties = properties;
        this.beanFactory = beanFactory;
    }

    public RedisConnectionFactory factory() {
        synchronized (lock) {
            if (factory != null) {
                return factory;
            }
            if (beanFactory.containsBean(REDIS_FACTORY_BEAN)) {
                factory = beanFactory.getBean(REDIS_FACTORY_BEAN, RedisConnectionFactory.class);
                return factory;
            }
            List<String> candidates = new ArrayList<>();
            for (String name : beanFactory.getBeanNamesForType(RedisConnectionFactory.class, true, false)) {
                if (!REDIS_FACTORY_BEAN.equals(name)) {
                    candidates.add(name);
                }
            }
            if (!candidates.isEmpty()) {
                factory = beanFactory.getBean(select(candidates), RedisConnectionFactory.class);
                return factory;
            }
            factory = createFactory();
            ownedFactory = true;
            return factory;
        }
    }

    public StringRedisTemplate template() {
        synchronized (lock) {
            if (template == null) {
                StringRedisTemplate created = new StringRedisTemplate(factory());
                created.afterPropertiesSet();
                template = created;
            }
            return template;
        }
    }

    private String select(List<String> candidates) {
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        String primary = null;
        if (beanFactory instanceof ConfigurableListableBeanFactory listable) {
            for (String candidate : candidates) {
                if (listable.getBeanDefinition(candidate).isPrimary()) {
                    if (primary != null) {
                        throw new NabehStoreConfigurationException(
                                "Multiple @Primary RedisConnectionFactory beans are candidates for Nabeh: " + primary
                                        + ", " + candidate + ". Set nabeh.persistence.redis.* or declare "
                                        + REDIS_FACTORY_BEAN + ".");
                    }
                    primary = candidate;
                }
            }
        }
        if (primary != null) {
            return primary;
        }
        throw new NabehStoreConfigurationException("Multiple RedisConnectionFactory beans are candidates for Nabeh: "
                + String.join(", ", candidates) + ". Declare " + REDIS_FACTORY_BEAN + " to select one.");
    }

    private RedisConnectionFactory createFactory() {
        if (!ClassUtils.isPresent("io.lettuce.core.RedisClient", getClass().getClassLoader())) {
            throw new NabehStoreConfigurationException("Redis stores require a Redis client on the classpath. Add "
                    + "org.springframework.boot:spring-boot-starter-data-redis.");
        }
        var redis = properties.getPersistence().getRedis();
        RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration(redis.getHost(), redis.getPort());
        configuration.setDatabase(redis.getDatabase());
        if (redis.getPassword() != null) {
            configuration.setPassword(RedisPassword.of(redis.getPassword()));
        }
        LettuceConnectionFactory created = new LettuceConnectionFactory(configuration);
        created.setUseSsl(redis.isSsl());
        created.afterPropertiesSet();
        return created;
    }

    @Override
    public void destroy() {
        synchronized (lock) {
            if (ownedFactory && factory instanceof DisposableBean disposable) {
                try {
                    disposable.destroy();
                } catch (Exception ignored) {
                    // Best effort on shutdown.
                }
            }
            factory = null;
            template = null;
        }
    }
}
