package io.github.nabehhq.nabeh.persistence;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import io.github.nabehhq.nabeh.properties.NabehProperties;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;

/**
 * Provides the Jedis {@link RedisClient} Spring AI's Redis vector store requires.
 * <p>
 * A host {@code RedisClient} bean wins; otherwise the client is built from a host {@code RedisConnectionFactory} when
 * one exists, and finally from {@code nabeh.persistence.redis.*}.
 */
public class NabehRedisClientHolder implements DisposableBean {

    private final NabehProperties properties;
    private final @Nullable RedisClient provided;
    private final @Nullable RedisConnectionFactory redisConnectionFactory;
    private @Nullable RedisClient owned;

    public NabehRedisClientHolder(NabehProperties properties, @Nullable RedisClient provided) {
        this(properties, provided, null);
    }

    public NabehRedisClientHolder(NabehProperties properties, @Nullable RedisClient provided,
            @Nullable RedisConnectionFactory redisConnectionFactory) {
        this.properties = properties;
        this.provided = provided;
        this.redisConnectionFactory = redisConnectionFactory;
    }

    public synchronized RedisClient client() {
        if (provided != null) {
            return provided;
        }
        if (owned == null) {
            String host = properties.getPersistence().getRedis().getHost();
            int port = properties.getPersistence().getRedis().getPort();
            String password = properties.getPersistence().getRedis().getPassword();
            int database = properties.getPersistence().getRedis().getDatabase();
            boolean ssl = properties.getPersistence().getRedis().isSsl();

            if (redisConnectionFactory instanceof LettuceConnectionFactory lettuce) {
                RedisStandaloneConfiguration configuration = lettuce.getStandaloneConfiguration();
                if (configuration != null) {
                    host = configuration.getHostName();
                    port = configuration.getPort();
                    database = configuration.getDatabase();
                    RedisPassword configuredPassword = configuration.getPassword();
                    password = configuredPassword != null
                            ? configuredPassword.toOptional().map(String::new).orElse(null)
                            : null;
                    ssl = lettuce.isUseSsl();
                }
            }

            DefaultJedisClientConfig.Builder config = DefaultJedisClientConfig.builder().database(database).ssl(ssl);
            if (password != null) {
                config.password(password);
            }
            owned = RedisClient.builder().hostAndPort(host, port).clientConfig(config.build()).build();
        }
        return owned;
    }

    @Override
    public synchronized void destroy() {
        if (owned != null) {
            try {
                owned.close();
            } catch (RuntimeException ignored) {
                // Best effort on shutdown.
            }
            owned = null;
        }
    }
}
