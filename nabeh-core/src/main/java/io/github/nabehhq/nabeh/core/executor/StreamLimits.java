package io.github.nabehhq.nabeh.core.executor;

import java.time.Duration;
import java.time.Instant;

/**
 * Limits applied to a streaming execution.
 *
 * @param fetchSize
 *            JDBC fetch size (PostgreSQL only; MySQL/MariaDB use MIN_VALUE)
 * @param maxRows
 *            hard row cap; the executor sets {@code setMaxRows(maxRows + 1)}
 * @param statementTimeout
 *            per-statement query timeout in seconds
 * @param deadline
 *            absolute job deadline
 */
public record StreamLimits(int fetchSize, int maxRows, Duration statementTimeout, Instant deadline) {
}
