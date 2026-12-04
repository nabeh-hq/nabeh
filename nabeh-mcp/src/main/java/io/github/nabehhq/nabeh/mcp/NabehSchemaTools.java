package io.github.nabehhq.nabeh.mcp;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

import io.github.nabehhq.nabeh.web.SanitizedSchemaResponse;

/**
 * MCP schema tools: {@code explain-schema}, {@code get-schema}, and {@code search-schema}. One bean so
 * {@code nabeh.mcp.tools.schema=false} removes all three.
 */
public class NabehSchemaTools {

    private final NabehMcpTools tools;
    private final McpErrorMapper errors;

    public NabehSchemaTools(NabehMcpTools tools, McpErrorMapper errors) {
        this.tools = tools;
        this.errors = errors;
    }

    @McpTool(name = "explain-schema", description = "Describe the database catalog Nabeh is allowed to query. Omit table for an index of names. Pass a table name for columns, samples, joins, and verified examples. Prefer get-schema for one-call type-aware discovery.", annotations = @McpTool.McpAnnotations(title = "Explain schema", readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false), generateOutputSchema = true)
    public ExplainSchemaResult explainSchema(
            @McpToolParam(description = "Table name. Omit for the catalog index.", required = false) @Nullable String table,
            @Nullable McpSyncRequestContext requestContext) {
        try {
            return tools.explainSchema(table, requestContext);
        } catch (RuntimeException ex) {
            throw errors.map(ex);
        }
    }

    @McpTool(name = "get-schema", description = "Return the full sanitized schema in one call - the same payload as the REST GET /api/schema: "
            + "tables with column types, descriptions and samples, joins, synonyms, verified queries, business terms, "
            + "dialect, and a schemaVersion hash. Call once per session, then cache. Use the tables filter for large catalogs.", annotations = @McpTool.McpAnnotations(title = "Get schema", readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false), generateOutputSchema = true)
    public SanitizedSchemaResponse getSchema(
            @McpToolParam(description = "Optional comma-separated table names to include. Omit for all tables.", required = false) @Nullable String tables,
            @Nullable McpSyncRequestContext requestContext) {
        try {
            return tools.getSchema(tables, requestContext);
        } catch (RuntimeException ex) {
            throw errors.map(ex);
        }
    }

    @McpTool(name = "search-schema", description = "Find relevant tables, columns, and business terms for a natural-language topic (for example 'revenue by city'). "
            + "Use when the catalog is too large for get-schema, or to discover which tables a metric lives in before writing SQL.", annotations = @McpTool.McpAnnotations(title = "Search schema", readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false), generateOutputSchema = true)
    public SearchSchemaResult searchSchema(
            @McpToolParam(description = "Natural-language topic or keyword", required = true) String query,
            @McpToolParam(description = "Max results. Omit for the server default.", required = false) @Nullable Integer topK,
            @Nullable McpSyncRequestContext requestContext) {
        try {
            return tools.searchSchema(query, topK, requestContext);
        } catch (RuntimeException ex) {
            throw errors.map(ex);
        }
    }
}
