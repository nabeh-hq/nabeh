package io.github.nabehhq.nabeh.persistence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.storage.JdbcConfig;

/**
 * Resolves the writable JDBC target for Nabeh persistence.
 * <p>
 * Resolution order:
 * <ol>
 * <li>a host bean named {@code nabehPersistenceDataSource};</li>
 * <li>{@code nabeh.persistence.jdbc.url};</li>
 * <li>the application's single writable {@link DataSource} bean.</li>
 * </ol>
 * The read-only {@code nabehDataSource} is never used, and a host that only has that read-only pool fails startup.
 */
public class NabehPersistenceDataSources implements DisposableBean {

    public static final String PERSISTENCE_DATASOURCE_BEAN = "nabehPersistenceDataSource";
    public static final String READ_ONLY_DATASOURCE_BEAN = "nabehDataSource";

    private final NabehProperties properties;
    private final ListableBeanFactory beanFactory;
    private final Object lock = new Object();
    private final List<HikariDataSource> owned = new ArrayList<>();

    private @Nullable DataSource shared;

    public NabehPersistenceDataSources(NabehProperties properties, ListableBeanFactory beanFactory) {
        this.properties = properties;
        this.beanFactory = beanFactory;
    }

    /**
     * Returns the shared writable DataSource, creating it lazily on first access.
     */
    public DataSource shared() {
        synchronized (lock) {
            if (shared != null) {
                return shared;
            }

            // 1. Check for explicitly declared persistence datasource
            if (beanFactory.containsBean(PERSISTENCE_DATASOURCE_BEAN)) {
                DataSource declared = beanFactory.getBean(PERSISTENCE_DATASOURCE_BEAN, DataSource.class);
                verifyWritable(declared, PERSISTENCE_DATASOURCE_BEAN);
                shared = declared;
                return shared;
            }

            // 2. Try to create from properties
            String url = trimToNull(getPersistenceJdbc().getUrl());
            if (url != null) {
                shared = createPool("nabeh-persistence-pool", url);
                return shared;
            }

            // 3. Fall back to application's writable DataSource
            shared = findApplicationDataSource();
            return shared;
        }
    }

    /**
     * Creates the shared pool from properties. Used by the {@code nabehPersistenceDataSource} bean to avoid recursive
     * self-resolution.
     */
    public DataSource sharedFromProperties() {
        synchronized (lock) {
            if (shared != null) {
                return shared;
            }
            String url = trimToNull(getPersistenceJdbc().getUrl());
            if (url == null) {
                throw new NabehStoreConfigurationException(
                        "nabeh.persistence.jdbc.url must be set to create nabehPersistenceDataSource.");
            }
            shared = createPool("nabeh-persistence-pool", url);
            return shared;
        }
    }

    private JdbcConfig getPersistenceJdbc() {
        return properties.getPersistence().getJdbc();
    }

    private DataSource findApplicationDataSource() {
        List<String> candidates = new ArrayList<>();
        for (String name : beanFactory.getBeanNamesForType(DataSource.class, true, false)) {
            if (!READ_ONLY_DATASOURCE_BEAN.equals(name) && !PERSISTENCE_DATASOURCE_BEAN.equals(name)) {
                candidates.add(name);
            }
        }
        if (candidates.isEmpty()) {
            throw noWritableDataSourceException();
        }
        String selected = candidates.size() == 1 ? candidates.get(0) : selectPrimaryOrFail(candidates);
        DataSource dataSource = beanFactory.getBean(selected, DataSource.class);
        verifyWritable(dataSource, selected);
        return dataSource;
    }

    private String selectPrimaryOrFail(List<String> candidates) {
        String primary = findPrimaryBean(candidates);
        if (primary != null) {
            return primary;
        }
        throw new NabehStoreConfigurationException("Multiple DataSource beans are candidates for Nabeh persistence: "
                + String.join(", ", candidates) + ". Set nabeh.persistence.jdbc.url or mark one as @Primary.");
    }

    @Nullable
    private String findPrimaryBean(List<String> candidates) {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory listable)) {
            return null;
        }
        String primary = null;
        for (String candidate : candidates) {
            if (listable.getBeanDefinition(candidate).isPrimary()) {
                if (primary != null) {
                    throw new NabehStoreConfigurationException(
                            "Multiple @Primary DataSource beans are candidates for Nabeh persistence: " + primary + ", "
                                    + candidate + ". Set nabeh.persistence.jdbc.url.");
                }
                primary = candidate;
            }
        }
        return primary;
    }

    private void verifyWritable(DataSource dataSource, String beanName) {
        if (!beanFactory.containsBean(READ_ONLY_DATASOURCE_BEAN)) {
            return;
        }
        Object readOnly = beanFactory.getBean(READ_ONLY_DATASOURCE_BEAN);
        if (readOnly == dataSource) {
            throw new NabehStoreConfigurationException(
                    "Nabeh persistence resolved to the read-only " + READ_ONLY_DATASOURCE_BEAN + " DataSource ("
                            + beanName + "). Configure a separate writable target.");
        }
    }

    private DataSource createPool(String poolName, String url) {
        JdbcConfig jdbc = getPersistenceJdbc();
        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setJdbcUrl(url);
        config.setUsername(jdbc.getUsername());
        config.setPassword(jdbc.getPassword());

        String driverClassName = jdbc.getDriverClassName();
        if (driverClassName != null && !driverClassName.isBlank()) {
            config.setDriverClassName(driverClassName);
        }
        config.setMaximumPoolSize(Math.max(1, jdbc.getMaximumPoolSize()));
        config.setReadOnly(false);

        try {
            HikariDataSource dataSource = new HikariDataSource(config);
            owned.add(dataSource);
            return dataSource;
        } catch (RuntimeException ex) {
            throw new NabehStoreConfigurationException("Failed to initialize the writable Nabeh persistence pool '"
                    + poolName + "'. " + "Check nabeh.persistence.jdbc.url and its credentials: " + ex.getMessage(),
                    ex);
        }
    }

    private static NabehStoreConfigurationException noWritableDataSourceException() {
        return new NabehStoreConfigurationException("No writable JDBC target is available for Nabeh. "
                + "Set nabeh.persistence.jdbc.url, or declare a writable DataSource bean in the application. "
                + "The read-only nabehDataSource pool is never used for persistence.");
    }

    private static @Nullable String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public void destroy() {
        synchronized (lock) {
            for (HikariDataSource dataSource : owned) {
                try {
                    dataSource.close();
                } catch (RuntimeException ignored) {
                    // Best effort on shutdown
                }
            }
            owned.clear();
            shared = null;
        }
    }

    /**
     * Returns a store type name for health details and conflict messages.
     */
    public static String storeTypeName(Object store) {
        String name = store.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (name.contains("pgvector")) {
            return "jdbc";
        }
        if (name.contains("redis")) {
            return "redis";
        }
        if (name.contains("simplevector")) {
            return "memory";
        }
        return "custom";
    }
}
