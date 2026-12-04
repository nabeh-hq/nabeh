package io.github.nabehhq.nabeh.properties;

/**
 * Configuration for caller-authored SQL execution (run-sql).
 */
public class RunSql {
    private boolean enabled = true;
    private int maxRows = 1000;
    private CountCheck countCheck = CountCheck.AUTO;
    private int maxSqlChars = 4000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        if (maxRows < 1) {
            throw new IllegalArgumentException("nabeh.run-sql.max-rows must be >= 1");
        }
        this.maxRows = maxRows;
    }

    public CountCheck getCountCheck() {
        return countCheck;
    }

    public void setCountCheck(CountCheck countCheck) {
        this.countCheck = countCheck != null ? countCheck : CountCheck.AUTO;
    }

    public int getMaxSqlChars() {
        return maxSqlChars;
    }

    public void setMaxSqlChars(int maxSqlChars) {
        if (maxSqlChars < 0) {
            throw new IllegalArgumentException("nabeh.run-sql.max-sql-chars must be >= 0");
        }
        this.maxSqlChars = maxSqlChars;
    }

    /**
     * Overflow detector for unbounded queries. There is deliberately no {@code OFF} value: the {@code cap + 1} backstop
     * is unconditional.
     */
    public enum CountCheck {
        /**
         * The execution itself is the probe: a server-side {@code LIMIT cap + 1} halts the database at {@code cap + 1}
         * rows. One round trip.
         */
        AUTO,
        /**
         * Run an exact {@code SELECT COUNT(*)} first; over-cap errors name the observed total and no rows are fetched.
         */
        ALWAYS
    }
}
