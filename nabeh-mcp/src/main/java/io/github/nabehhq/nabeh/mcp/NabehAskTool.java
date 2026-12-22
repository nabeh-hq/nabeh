package io.github.nabehhq.nabeh.mcp;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

/**
 * MCP {@code ask} tool. Kept separate from the schema tools so {@code nabeh.mcp.tools.ask=false} removes it from
 * {@code tools/list} entirely.
 */
public class NabehAskTool {

    private final NabehMcpTools tools;
    private final McpErrorMapper errors;

    public NabehAskTool(NabehMcpTools tools, McpErrorMapper errors) {
        this.tools = tools;
        this.errors = errors;
    }

    @McpTool(name = "ask", description = "Answer a natural-language question about the database or paginate through an earlier ask's result set. "
            + "The question may be in any supported language. Provide EITHER `question` OR `cursor` (never both). "
            + "When `hasMore` is true, the returned rows are only the current page (`offset`..`offset+rows.length-1`). "
            + "Never claim a truncated page is the complete dataset. Always pass `cursor = nextCursor` (omitting `question`) to fetch the next page, or narrow/aggregate the query. "
            + "Do not paginate blindly past a few pages; ask the user before fetching more.", annotations = @McpTool.McpAnnotations(title = "Ask Nabeh", readOnlyHint = true, destructiveHint = false, idempotentHint = false, openWorldHint = true), generateOutputSchema = true)
    public AskToolResult ask(
            @McpToolParam(description = "Natural-language question in any supported language. Required unless `cursor` is provided.", required = false) @Nullable String question,
            @McpToolParam(description = "Opaque pagination cursor (`nextCursor` or `prevCursor`) from an earlier `ask` response to fetch another page with zero LLM calls. Omit `question` when passing `cursor`.", required = false) @Nullable String cursor,
            @McpToolParam(description = "IANA timezone, for example Africa/Cairo. Omit to use the server default.", required = false) @Nullable String timezone,
            @McpToolParam(description = "Reuse this id to follow up on an earlier ask. Omit for a single question.", required = false) @Nullable String conversationId,
            @McpToolParam(description = "Maximum rows to include in the result. Omit for the server default of 100. Cannot exceed nabeh.mcp.max-preview-rows or the query row cap.", required = false) @Nullable Integer maxRows,
            @McpToolParam(description = "Synthesize the prose answer with a server-side LLM call (extra latency). Default: server policy (nabeh.mcp.synthesize-answer, false). Set true to receive an answer string.", required = false) @Nullable String synthesizeAnswer,
            @McpToolParam(description = "Optional BCP 47 locale hint (for example en, ar, fr). Omit to use the server default.", required = false) @Nullable String locale,
            @Nullable McpSyncRequestContext requestContext) {
        try {
            return tools.ask(question, cursor, timezone, conversationId, maxRows, synthesizeAnswer, locale,
                    requestContext);
        } catch (RuntimeException ex) {
            throw errors.map(ex);
        }
    }
}
