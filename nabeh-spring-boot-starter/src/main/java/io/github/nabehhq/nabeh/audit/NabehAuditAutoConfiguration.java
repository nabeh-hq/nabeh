package io.github.nabehhq.nabeh.audit;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration;
import io.github.nabehhq.nabeh.autoconfigure.NabehPersistenceAutoConfiguration;
import io.github.nabehhq.nabeh.persistence.NabehPersistenceDataSources;
import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * Ask audit store and its retention sweep. Runs before {@link NabehAutoConfiguration} so {@code NabehService} can
 * record into the store. Skipped when {@code nabeh.enabled=false} or {@code nabeh.audit.enabled=false}, which also
 * skips the sweep.
 */
@AutoConfiguration(before = NabehAutoConfiguration.class, after = NabehPersistenceAutoConfiguration.class)
@EnableConfigurationProperties(NabehProperties.class)
@ConditionalOnProperty(prefix = "nabeh", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(prefix = "nabeh.audit", name = "enabled", havingValue = "true", matchIfMissing = true)
public class NabehAuditAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(NabehAuditAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(AskAudit.class)
    public AskAudit askAudit(NabehProperties properties, ObjectProvider<NabehPersistenceDataSources> persistence) {
        String store = properties.getAudit().getStore();
        String selected = normalize(store);
        if ("memory".equals(selected)) {
            return new InMemoryAskAudit();
        }
        DataSource dataSource = resolve(persistence.getIfAvailable());
        if (dataSource == null) {
            log.warn("Ask audit is saving in memory (nabeh.audit.store={}): no writable persistence datasource. "
                    + "Rows will not survive a restart.", selected);
            return new InMemoryAskAudit();
        }
        try {
            return new JdbcAskAudit(dataSource);
        } catch (JdbcAskAudit.UnsupportedDialectException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            if ("jdbc".equals(selected)) {
                throw new IllegalStateException("nabeh.audit.store=jdbc but JDBC setup failed (" + ex + ")", ex);
            }
            log.error("Ask audit is saving in memory (nabeh.audit.store={}): JDBC setup failed ({}). "
                    + "Rows will not survive a restart.", selected, ex, ex);
            return new InMemoryAskAudit();
        }
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    public AskAuditRetention nabehAuditRetention(AskAudit audit, NabehProperties properties) {
        return new AskAuditRetention(audit, properties.getAudit().getRetention(),
                properties.getAudit().getSweepInterval());
    }

    private static String normalize(String store) {
        String selected = store == null ? "auto" : store.trim().toLowerCase();
        if (!"auto".equals(selected) && !"jdbc".equals(selected) && !"memory".equals(selected)) {
            throw new IllegalStateException("nabeh.audit.store must be auto, jdbc, or memory, but was '" + store + "'");
        }
        return selected;
    }

    /**
     * The shared writable datasource, or null when this process has none. A missing datasource is not a startup
     * failure: the caller saves asks in memory.
     */
    private static DataSource resolve(NabehPersistenceDataSources persistence) {
        if (persistence == null) {
            return null;
        }
        try {
            return persistence.shared();
        } catch (RuntimeException ex) {
            log.debug("Ask audit found no writable persistence datasource: {}", ex.getMessage());
            return null;
        }
    }
}
