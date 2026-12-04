package io.github.nabehhq.nabeh.autoconfigure;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

import com.zaxxer.hikari.pool.HikariPool;

/**
 * Diagnostics when connecting to the dedicated Nabeh read-only DataSource fails.
 */
public class DatabaseConnectionFailureAnalyzer extends AbstractFailureAnalyzer<HikariPool.PoolInitializationException> {

    @Override
    protected @Nullable FailureAnalysis analyze(Throwable rootFailure, HikariPool.PoolInitializationException cause) {
        String description = "Nabeh failed to initialize the dedicated read-only DataSource pool: "
                + cause.getMessage();
        String action = "Verify your 'nabeh.datasource.url', 'nabeh.datasource.username', and 'nabeh.datasource.password' settings, "
                + "ensure the target database server is reachable, and check network firewalls.";

        return new FailureAnalysis(description, action, cause);
    }
}
