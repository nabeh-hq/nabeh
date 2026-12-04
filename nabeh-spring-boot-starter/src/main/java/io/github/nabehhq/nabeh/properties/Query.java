package io.github.nabehhq.nabeh.properties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for query execution limits and behavior.
 */
public class Query {
    private String timezone = "UTC";
    private int defaultLimit = 100;
    private int maxRows = 1000;
    private int maxQuestionChars = 2000;
    private int maxRepairAttempts = 3;
    private Duration statementTimeout = Duration.ofSeconds(5);
    private long maxBytes = 2 * 1024 * 1024L;
    private int maxConcurrentQueries = 10;
    private boolean countOnTruncate = true;
    private List<String> denyFunctions = new ArrayList<>();
    private boolean explainCheckEnabled = true;
    private long maxEstimatedRows = 100_000L;

    /**
     * When a result hit the row limit, run a COUNT(*) over the query without that limit so the answer and UI can report
     * the real total instead of the capped row count.
     */
    public boolean isCountOnTruncate() {
        return countOnTruncate;
    }

    public void setCountOnTruncate(boolean countOnTruncate) {
        this.countOnTruncate = countOnTruncate;
    }

    public String getTimezone() {
        return timezone;
    }

    public void setTimezone(String timezone) {
        this.timezone = timezone;
    }

    public int getDefaultLimit() {
        return defaultLimit;
    }

    public void setDefaultLimit(int defaultLimit) {
        this.defaultLimit = defaultLimit;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        this.maxRows = maxRows;
    }

    public int getMaxQuestionChars() {
        return maxQuestionChars;
    }

    public void setMaxQuestionChars(int maxQuestionChars) {
        this.maxQuestionChars = maxQuestionChars;
    }

    public int getMaxRepairAttempts() {
        return maxRepairAttempts;
    }

    public void setMaxRepairAttempts(int maxRepairAttempts) {
        this.maxRepairAttempts = maxRepairAttempts;
    }

    public Duration getStatementTimeout() {
        return statementTimeout;
    }

    public void setStatementTimeout(Duration statementTimeout) {
        this.statementTimeout = statementTimeout;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public void setMaxBytes(long maxBytes) {
        this.maxBytes = maxBytes;
    }

    public int getMaxConcurrentQueries() {
        return maxConcurrentQueries;
    }

    public void setMaxConcurrentQueries(int maxConcurrentQueries) {
        this.maxConcurrentQueries = maxConcurrentQueries;
    }

    public List<String> getDenyFunctions() {
        return denyFunctions;
    }

    public void setDenyFunctions(List<String> denyFunctions) {
        this.denyFunctions = denyFunctions;
    }

    public boolean isExplainCheckEnabled() {
        return explainCheckEnabled;
    }

    public void setExplainCheckEnabled(boolean explainCheckEnabled) {
        this.explainCheckEnabled = explainCheckEnabled;
    }

    public long getMaxEstimatedRows() {
        return maxEstimatedRows;
    }

    public void setMaxEstimatedRows(long maxEstimatedRows) {
        this.maxEstimatedRows = maxEstimatedRows;
    }
}
