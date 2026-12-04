package io.github.nabehhq.nabeh.mcp;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

/**
 * MCP {@code run-sql} tool, registered only when {@code nabeh.run-sql.enabled=true}.
 */
public class NabehRunSqlTool {

    private final NabehMcpTools tools;
    private final McpErrorMapper errors;

    public NabehRunSqlTool(NabehMcpTools tools, McpErrorMapper errors) {
        this.tools = tools;
        this.errors = errors;
    }

    @McpTool(name = "run-sql", description = "Execute SQL you wrote yourself against the read-only database, through Nabeh's validation pipeline "
            + "(SELECT only, single statement, schema allow-list, EXPLAIN guard). Returns raw rows. If the result would "
            + "exceed the server's row limit the call FAILS with TOO_MANY_ROWS instead of truncating - narrow the query "
            + "with WHERE, aggregate, or add an explicit LIMIT. Set dryRun=true to validate without executing.", annotations = @McpTool.McpAnnotations(title = "Run SQL", readOnlyHint = true, destructiveHint = false, idempotentHint = false, openWorldHint = false), generateOutputSchema = true)
    public RunSqlToolResult runSql(
            @McpToolParam(description = "A single SELECT statement, within the server's configured character limit", required = true) String sql,
            @McpToolParam(description = "Validate and EXPLAIN only; execute nothing.", required = false) @Nullable String dryRun,
            @McpToolParam(description = "Max preview rows in the response. Does not change the row limit.", required = false) @Nullable Integer maxRows,
            @Nullable McpSyncRequestContext requestContext) {
        try {
            return tools.runSql(sql, dryRun, maxRows, requestContext);
        } catch (RuntimeException ex) {
            throw errors.map(ex);
        }
    }
}
