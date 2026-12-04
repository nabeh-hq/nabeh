package io.github.nabehhq.nabeh.properties;

import io.github.nabehhq.nabeh.properties.storage.JdbcConfig;
import io.github.nabehhq.nabeh.properties.storage.RedisConfig;

/**
 * One optional writable target shared by features that select {@code jdbc} or {@code redis}. It is never the read-only
 * {@code nabehDataSource}.
 */
public class Persistence {
    private final JdbcConfig jdbc = new JdbcConfig();
    private final RedisConfig redis = new RedisConfig();

    public JdbcConfig getJdbc() {
        return jdbc;
    }

    public RedisConfig getRedis() {
        return redis;
    }
}
