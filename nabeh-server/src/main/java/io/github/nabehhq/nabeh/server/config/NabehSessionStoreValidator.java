package io.github.nabehhq.nabeh.server.config;

import java.util.Locale;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import io.github.nabehhq.nabeh.persistence.NabehStoreConfigurationException;

/**
 * Fails fast on an unknown {@code nabeh.session.store} value instead of silently falling back to in-memory servlet
 * sessions.
 */
@Configuration(proxyBeanMethods = false)
public class NabehSessionStoreValidator implements InitializingBean {

    private final String store;

    public NabehSessionStoreValidator(@Value("${nabeh.session.store:memory}") String store) {
        this.store = store;
    }

    @Override
    public void afterPropertiesSet() {
        String normalized = store == null || store.isBlank() ? "memory" : store.trim().toLowerCase(Locale.ROOT);
        if (!"memory".equals(normalized) && !"jdbc".equals(normalized) && !"redis".equals(normalized)) {
            throw new NabehStoreConfigurationException(
                    "Unsupported nabeh.session.store='" + store + "' (expected memory, jdbc, or redis).");
        }
    }
}
