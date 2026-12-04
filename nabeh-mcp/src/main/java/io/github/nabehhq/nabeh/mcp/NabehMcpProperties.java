package io.github.nabehhq.nabeh.mcp;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the MCP tool surface. Transport settings stay on {@code spring.ai.mcp.server.*}.
 */
@ConfigurationProperties(prefix = "nabeh.mcp")
public class NabehMcpProperties {

    private boolean enabled = true;
    private int maxPreviewRows = 100;
    private boolean includeSql = true;
    private boolean synthesizeAnswer = false;
    private int maxResultBytes = 256 * 1024;
    private final Tools tools = new Tools();
    private final Schema schema = new Schema();
    private final Security security = new Security();
    private final RateLimit rateLimit = new RateLimit();
    private final Audit audit = new Audit();
    private final Cancellation cancellation = new Cancellation();
    private final Pagination pagination = new Pagination();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxPreviewRows() {
        return maxPreviewRows;
    }

    public void setMaxPreviewRows(int maxPreviewRows) {
        this.maxPreviewRows = maxPreviewRows;
    }

    public boolean isIncludeSql() {
        return includeSql;
    }

    public void setIncludeSql(boolean includeSql) {
        this.includeSql = includeSql;
    }

    /**
     * Default for the MCP {@code ask} {@code synthesizeAnswer} argument when a client omits it. HTTP and in-process
     * callers are unaffected.
     */
    public boolean isSynthesizeAnswer() {
        return synthesizeAnswer;
    }

    public void setSynthesizeAnswer(boolean synthesizeAnswer) {
        this.synthesizeAnswer = synthesizeAnswer;
    }

    public int getMaxResultBytes() {
        return maxResultBytes;
    }

    public void setMaxResultBytes(int maxResultBytes) {
        this.maxResultBytes = maxResultBytes;
    }

    public Tools getTools() {
        return tools;
    }

    public Schema getSchema() {
        return schema;
    }

    public Security getSecurity() {
        return security;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public Audit getAudit() {
        return audit;
    }

    public Cancellation getCancellation() {
        return cancellation;
    }

    public Pagination getPagination() {
        return pagination;
    }

    /**
     * Rows copied into the {@code ask}/{@code run-sql} tool result. A request may ask for fewer. The result is at least
     * 1 and never above this property or the pipeline cap.
     */
    public int previewRows(int queryMaxRows, @Nullable Integer requested) {
        int cap = Math.max(1, maxPreviewRows);
        if (requested != null) {
            cap = Math.min(cap, Math.max(1, requested));
        }
        if (queryMaxRows > 0 && cap > queryMaxRows) {
            return queryMaxRows;
        }
        return cap;
    }

    /**
     * Per-tool registration flags. A disabled tool is absent from {@code tools/list}, not merely rejecting at call
     * time.
     */
    public static class Tools {
        private boolean ask = true;
        private boolean schema = true;
        private boolean sql = true;

        public boolean isAsk() {
            return ask;
        }

        public void setAsk(boolean ask) {
            this.ask = ask;
        }

        public boolean isSchema() {
            return schema;
        }

        public void setSchema(boolean schema) {
            this.schema = schema;
        }

        public boolean isSql() {
            return sql;
        }

        public void setSql(boolean sql) {
            this.sql = sql;
        }
    }

    public static class Schema {
        private final Search search = new Search();

        public Search getSearch() {
            return search;
        }

        public static class Search {
            private int maxResults = 10;

            public int getMaxResults() {
                return maxResults;
            }

            public void setMaxResults(int maxResults) {
                if (maxResults < 1) {
                    throw new IllegalArgumentException("nabeh.mcp.schema.search.max-results must be >= 1");
                }
                this.maxResults = maxResults;
            }
        }
    }

    /**
     * Optional per-tool authority gate. Default off keeps the v0.1 contract.
     */
    public static class Security {
        private boolean enabled = false;
        private final Authority authority = new Authority();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Authority getAuthority() {
            return authority;
        }

        public static class Authority {
            private String ask = "NABEH_MCP_ASK";
            private String schema = "NABEH_MCP_SCHEMA";
            private String sql = "NABEH_MCP_SQL";

            public String getAsk() {
                return ask;
            }

            public void setAsk(String ask) {
                this.ask = ask;
            }

            public String getSchema() {
                return schema;
            }

            public void setSchema(String schema) {
                this.schema = schema;
            }

            public String getSql() {
                return sql;
            }

            public void setSql(String sql) {
                this.sql = sql;
            }
        }
    }

    /**
     * Optional per-caller token bucket and in-flight cap. Default off.
     */
    public static class RateLimit {
        private boolean enabled = false;
        private int requestsPerMinute = 60;
        private int concurrentPerCaller = 2;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getRequestsPerMinute() {
            return requestsPerMinute;
        }

        public void setRequestsPerMinute(int requestsPerMinute) {
            if (requestsPerMinute < 1) {
                throw new IllegalArgumentException("nabeh.mcp.rate-limit.requests-per-minute must be >= 1");
            }
            this.requestsPerMinute = requestsPerMinute;
        }

        public int getConcurrentPerCaller() {
            return concurrentPerCaller;
        }

        public void setConcurrentPerCaller(int concurrentPerCaller) {
            if (concurrentPerCaller < 1) {
                throw new IllegalArgumentException("nabeh.mcp.rate-limit.concurrent-per-caller must be >= 1");
            }
            this.concurrentPerCaller = concurrentPerCaller;
        }
    }

    /**
     * Optional structured audit. Raw text is opt-in; hashes are always safe to emit.
     */
    public static class Audit {
        private boolean enabled = false;
        private boolean includeSql = false;
        private boolean includeQuestion = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isIncludeSql() {
            return includeSql;
        }

        public void setIncludeSql(boolean includeSql) {
            this.includeSql = includeSql;
        }

        public boolean isIncludeQuestion() {
            return includeQuestion;
        }

        public void setIncludeQuestion(boolean includeQuestion) {
            this.includeQuestion = includeQuestion;
        }
    }

    public static class Cancellation {
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class Pagination {
        private int maxConsecutivePages = 5;

        public int getMaxConsecutivePages() {
            return maxConsecutivePages;
        }

        public void setMaxConsecutivePages(int maxConsecutivePages) {
            this.maxConsecutivePages = Math.max(0, maxConsecutivePages);
        }
    }
}
