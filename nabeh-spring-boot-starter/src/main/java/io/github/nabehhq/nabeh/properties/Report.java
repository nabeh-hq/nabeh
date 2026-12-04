package io.github.nabehhq.nabeh.properties;

import java.time.Duration;
import java.util.Locale;

/**
 * Configuration for report generation.
 */
public class Report {
    private boolean enabled = false;
    private boolean startupFailOrphans = true;
    private Duration heartbeat = Duration.ofSeconds(15);
    private Duration heartbeatGrace = Duration.ofSeconds(60);
    private int recoveryAttempts = 3;
    private int maxRows = 500_000;
    private long maxBytes = 128L * 1024 * 1024;
    private Duration statementTimeout = Duration.ofSeconds(300);
    private Duration jobTimeout = Duration.ofMinutes(15);
    private int fetchSize = 1000;
    private int maxConcurrentReports = 2;
    private int queueCapacity = 50;
    private int maxActivePerActor = 3;
    private long maxEstimatedRows = 2_000_000L;
    private Duration ttl = Duration.ofDays(7);
    private String defaultFormat = "csv";
    private boolean allowAnonymous = false;
    private int maxQuestionLength = 4000;
    private final Storage storage = new Storage();
    private final S3 s3 = new S3();
    private final Local local = new Local();
    private final Metadata metadata = new Metadata();
    private final Schedule schedule = new Schedule();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isStartupFailOrphans() {
        return startupFailOrphans;
    }

    public void setStartupFailOrphans(boolean startupFailOrphans) {
        this.startupFailOrphans = startupFailOrphans;
    }

    public Duration getHeartbeat() {
        return heartbeat;
    }

    public void setHeartbeat(Duration heartbeat) {
        if (heartbeat == null || heartbeat.toSeconds() < 5 || heartbeat.toSeconds() > 60) {
            throw new IllegalArgumentException("nabeh.report.heartbeat must be between 5s and 60s");
        }
        this.heartbeat = heartbeat;
    }

    public Duration getHeartbeatGrace() {
        return heartbeatGrace;
    }

    public void setHeartbeatGrace(Duration heartbeatGrace) {
        if (heartbeatGrace == null || heartbeatGrace.toSeconds() < 20 || heartbeatGrace.toSeconds() > 300) {
            throw new IllegalArgumentException("nabeh.report.heartbeat-grace must be between 20s and 5m");
        }
        this.heartbeatGrace = heartbeatGrace;
    }

    public int getRecoveryAttempts() {
        return recoveryAttempts;
    }

    public void setRecoveryAttempts(int recoveryAttempts) {
        if (recoveryAttempts < 1 || recoveryAttempts > 10) {
            throw new IllegalArgumentException("nabeh.report.recovery-attempts must be between 1 and 10");
        }
        this.recoveryAttempts = recoveryAttempts;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        if (maxRows < 1 || maxRows > 5_000_000) {
            throw new IllegalArgumentException("nabeh.report.max-rows must be between 1 and 5,000,000");
        }
        this.maxRows = maxRows;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public void setMaxBytes(long maxBytes) {
        if (maxBytes < 5_242_880L || maxBytes > 2L * 1024 * 1024 * 1024) {
            throw new IllegalArgumentException("nabeh.report.max-bytes must be between 5 MiB and 2 GiB");
        }
        this.maxBytes = maxBytes;
    }

    public Duration getStatementTimeout() {
        return statementTimeout;
    }

    public void setStatementTimeout(Duration statementTimeout) {
        if (statementTimeout == null || statementTimeout.isNegative() || statementTimeout.isZero()
                || statementTimeout.toSeconds() < 1 || statementTimeout.toSeconds() > 3600) {
            throw new IllegalArgumentException("nabeh.report.statement-timeout must be between 1s and 1h");
        }
        this.statementTimeout = statementTimeout;
    }

    public Duration getJobTimeout() {
        return jobTimeout;
    }

    public void setJobTimeout(Duration jobTimeout) {
        if (jobTimeout == null || jobTimeout.isNegative() || jobTimeout.isZero() || jobTimeout.toSeconds() < 1
                || jobTimeout.toSeconds() > 24 * 3600) {
            throw new IllegalArgumentException("nabeh.report.job-timeout must be positive");
        }
        this.jobTimeout = jobTimeout;
    }

    public int getFetchSize() {
        return fetchSize;
    }

    public void setFetchSize(int fetchSize) {
        if (fetchSize < 100 || fetchSize > 10_000) {
            throw new IllegalArgumentException("nabeh.report.fetch-size must be between 100 and 10,000");
        }
        this.fetchSize = fetchSize;
    }

    public int getMaxConcurrentReports() {
        return maxConcurrentReports;
    }

    public void setMaxConcurrentReports(int maxConcurrentReports) {
        if (maxConcurrentReports < 1 || maxConcurrentReports > 64) {
            throw new IllegalArgumentException("nabeh.report.max-concurrent-reports must be between 1 and 64");
        }
        this.maxConcurrentReports = maxConcurrentReports;
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
        if (queueCapacity < 0 || queueCapacity > 10_000) {
            throw new IllegalArgumentException("nabeh.report.queue-capacity must be between 0 and 10,000");
        }
        this.queueCapacity = queueCapacity;
    }

    public int getMaxActivePerActor() {
        return maxActivePerActor;
    }

    public void setMaxActivePerActor(int maxActivePerActor) {
        if (maxActivePerActor < 1) {
            throw new IllegalArgumentException("nabeh.report.max-active-per-actor must be >= 1");
        }
        this.maxActivePerActor = maxActivePerActor;
    }

    public long getMaxEstimatedRows() {
        return maxEstimatedRows;
    }

    public void setMaxEstimatedRows(long maxEstimatedRows) {
        if (maxEstimatedRows <= 0) {
            throw new IllegalArgumentException("nabeh.report.max-estimated-rows must be > 0");
        }
        this.maxEstimatedRows = maxEstimatedRows;
    }

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero() || ttl.toHours() < 1 || ttl.toDays() > 365) {
            throw new IllegalArgumentException("nabeh.report.ttl must be between 1h and 365d");
        }
        this.ttl = ttl;
    }

    public String getDefaultFormat() {
        return defaultFormat;
    }

    public void setDefaultFormat(String defaultFormat) {
        if (defaultFormat == null || defaultFormat.isBlank()) {
            throw new IllegalArgumentException("nabeh.report.default-format must not be blank");
        }
        this.defaultFormat = defaultFormat.trim().toLowerCase(Locale.ROOT);
    }

    public boolean isAllowAnonymous() {
        return allowAnonymous;
    }

    public void setAllowAnonymous(boolean allowAnonymous) {
        this.allowAnonymous = allowAnonymous;
    }

    public int getMaxQuestionLength() {
        return maxQuestionLength;
    }

    public void setMaxQuestionLength(int maxQuestionLength) {
        if (maxQuestionLength < 1 || maxQuestionLength > 10_000) {
            throw new IllegalArgumentException("nabeh.report.max-question-length must be between 1 and 10,000");
        }
        this.maxQuestionLength = maxQuestionLength;
    }

    public Storage getStorage() {
        return storage;
    }

    public S3 getS3() {
        return s3;
    }

    public Local getLocal() {
        return local;
    }

    public Metadata getMetadata() {
        return metadata;
    }

    public Schedule getSchedule() {
        return schedule;
    }

    /**
     * {@code nabeh.report.storage.*}.
     */
    public static class Storage {
        private String type = "auto";

        public String getType() {
            return type;
        }

        public void setType(String type) {
            String v = type == null ? "auto" : type.trim().toLowerCase(Locale.ROOT);
            if (!"auto".equals(v) && !"local".equals(v) && !"s3".equals(v)) {
                throw new IllegalArgumentException("nabeh.report.storage.type must be auto, local, or s3");
            }
            this.type = v;
        }
    }

    /**
     * {@code nabeh.report.s3.*}.
     */
    public static class S3 {
        private String bucket = "";
        private String prefix = "reports/";
        private String region = "";
        private String endpoint = "";
        private String presignEndpoint = "";
        private boolean pathStyleAccess = false;
        private String sse = "AES256";
        private boolean presignedDownload = true;
        private Duration presignedTtl = Duration.ofMinutes(5);

        public String getBucket() {
            return bucket;
        }

        public void setBucket(String bucket) {
            this.bucket = bucket == null ? "" : bucket.trim();
        }

        public String getPrefix() {
            return prefix;
        }

        public void setPrefix(String prefix) {
            this.prefix = prefix == null ? "reports/" : prefix.trim();
        }

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region == null ? "" : region.trim();
        }

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint == null ? "" : endpoint.trim();
        }

        /**
         * Endpoint embedded in presigned download URLs. Use it when the server reaches S3 through an internal hostname
         * that browsers cannot resolve. Defaults to {@link #getEndpoint()} when blank.
         */
        public String getPresignEndpoint() {
            return presignEndpoint;
        }

        public void setPresignEndpoint(String presignEndpoint) {
            this.presignEndpoint = presignEndpoint == null ? "" : presignEndpoint.trim();
        }

        public boolean isPathStyleAccess() {
            return pathStyleAccess;
        }

        public void setPathStyleAccess(boolean pathStyleAccess) {
            this.pathStyleAccess = pathStyleAccess;
        }

        public String getSse() {
            return sse;
        }

        public void setSse(String sse) {
            String v = sse == null ? "AES256" : sse.trim().toUpperCase(Locale.ROOT);
            if (!"AES256".equals(v) && !"NONE".equals(v)) {
                throw new IllegalArgumentException("nabeh.report.s3.sse must be AES256 or none");
            }
            this.sse = v;
        }

        public boolean isPresignedDownload() {
            return presignedDownload;
        }

        public void setPresignedDownload(boolean presignedDownload) {
            this.presignedDownload = presignedDownload;
        }

        public Duration getPresignedTtl() {
            return presignedTtl;
        }

        public void setPresignedTtl(Duration presignedTtl) {
            if (presignedTtl == null || presignedTtl.isNegative() || presignedTtl.isZero()
                    || presignedTtl.toMinutes() < 1 || presignedTtl.toHours() > 1) {
                throw new IllegalArgumentException("nabeh.report.s3.presigned-ttl must be between 1m and 1h");
            }
            this.presignedTtl = presignedTtl;
        }
    }

    /**
     * {@code nabeh.report.local.*}.
     */
    public static class Local {
        private String path = "data/reports";

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            String v = path == null ? "" : path.trim();
            this.path = v.isEmpty() ? "data/reports" : v;
        }
    }

    /**
     * {@code nabeh.report.metadata.*}.
     */
    public static class Metadata {
        private String store = "auto";

        public String getStore() {
            return store;
        }

        public void setStore(String store) {
            String v = store == null ? "auto" : store.trim().toLowerCase(Locale.ROOT);
            if (!"auto".equals(v) && !"memory".equals(v) && !"jdbc".equals(v)) {
                throw new IllegalArgumentException("nabeh.report.metadata.store must be auto, memory, or jdbc");
            }
            this.store = v;
        }
    }

    /**
     * {@code nabeh.report.schedule.*}. The ticker runs only when reports are enabled and this flag is true. Definitions
     * stay readable when it is false.
     */
    public static class Schedule {
        private boolean enabled = true;
        private Duration tick = Duration.ofMinutes(1);
        private int maxDuePerTick = 10;
        private Duration minInterval = Duration.ofHours(1);
        private int failurePauseThreshold = 5;
        private int historySize = 30;
        private int maxPerQuery = 20;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getTick() {
            return tick;
        }

        public void setTick(Duration tick) {
            if (tick == null || tick.compareTo(Duration.ofSeconds(15)) < 0
                    || tick.compareTo(Duration.ofMinutes(5)) > 0) {
                throw new IllegalArgumentException("nabeh.report.schedule.tick must be between 15s and 5m");
            }
            this.tick = tick;
        }

        public int getMaxDuePerTick() {
            return maxDuePerTick;
        }

        public void setMaxDuePerTick(int maxDuePerTick) {
            if (maxDuePerTick < 1 || maxDuePerTick > 100) {
                throw new IllegalArgumentException("nabeh.report.schedule.max-due-per-tick must be between 1 and 100");
            }
            this.maxDuePerTick = maxDuePerTick;
        }

        public Duration getMinInterval() {
            return minInterval;
        }

        public void setMinInterval(Duration minInterval) {
            if (minInterval == null || minInterval.compareTo(Duration.ofMinutes(15)) < 0
                    || minInterval.compareTo(Duration.ofHours(24)) > 0) {
                throw new IllegalArgumentException("nabeh.report.schedule.min-interval must be between 15m and 24h");
            }
            this.minInterval = minInterval;
        }

        public int getFailurePauseThreshold() {
            return failurePauseThreshold;
        }

        public void setFailurePauseThreshold(int failurePauseThreshold) {
            if (failurePauseThreshold < 1 || failurePauseThreshold > 100) {
                throw new IllegalArgumentException(
                        "nabeh.report.schedule.failure-pause-threshold must be between 1 and 100");
            }
            this.failurePauseThreshold = failurePauseThreshold;
        }

        public int getHistorySize() {
            return historySize;
        }

        public int getMaxPerQuery() {
            return maxPerQuery;
        }

        public void setMaxPerQuery(int maxPerQuery) {
            if (maxPerQuery < 1 || maxPerQuery > 100) {
                throw new IllegalArgumentException("nabeh.report.schedule.max-per-query must be between 1 and 100");
            }
            this.maxPerQuery = maxPerQuery;
        }

        public void setHistorySize(int historySize) {
            if (historySize < 1 || historySize > 200) {
                throw new IllegalArgumentException("nabeh.report.schedule.history-size must be between 1 and 200");
            }
            this.historySize = historySize;
        }
    }
}
