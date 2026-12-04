package io.github.nabehhq.nabeh.mcp;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.method.tool.utils.McpJsonSchemaGenerator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the MCP contract clients see: stable tool names, safety hints, and a generated JSON Schema for both arguments
 * and structured results.
 */
class McpToolContractTest {

    private static final List<Class<?>> TOOL_BEANS = List.of(NabehAskTool.class, NabehSchemaTools.class,
            NabehRunSqlTool.class);

    @Test
    void everyToolHasAStableNameAndSafetyAnnotations() {
        Map<String, McpTool> tools = toolsByName();

        assertThat(tools).containsOnlyKeys("ask", "explain-schema", "get-schema", "search-schema", "run-sql");
        for (McpTool tool : tools.values()) {
            McpTool.McpAnnotations annotations = tool.annotations();
            assertThat(annotations.readOnlyHint()).as(tool.name()).isTrue();
            assertThat(annotations.destructiveHint()).as(tool.name()).isFalse();
            assertThat(annotations.title()).as(tool.name()).isNotBlank();
        }

        assertThat(tools.get("ask").annotations().idempotentHint()).isFalse();
        assertThat(tools.get("run-sql").annotations().idempotentHint()).isFalse();
        assertThat(tools.get("get-schema").annotations().idempotentHint()).isTrue();
        assertThat(tools.get("ask").annotations().openWorldHint()).isTrue();
        assertThat(tools.get("run-sql").annotations().openWorldHint()).isFalse();
    }

    @Test
    void everyToolGeneratesInputAndOutputSchemas() throws Exception {
        for (Map.Entry<String, McpTool> entry : toolsByName().entrySet()) {
            McpTool tool = entry.getValue();
            Method method = methodFor(entry.getKey());

            assertThat(tool.generateOutputSchema()).as(entry.getKey()).isTrue();
            assertThat(McpJsonSchemaGenerator.generateForMethodInput(method)).as("input schema for %s", entry.getKey())
                    .isNotBlank().contains("\"type\"");
            assertThat(McpJsonSchemaGenerator.generateFromType(method.getGenericReturnType()))
                    .as("output schema for %s", entry.getKey()).isNotBlank().contains("\"type\"");
        }
    }

    private static Map<String, McpTool> toolsByName() {
        Map<String, McpTool> tools = new LinkedHashMap<>();
        for (Class<?> bean : TOOL_BEANS) {
            for (Method method : bean.getDeclaredMethods()) {
                McpTool tool = method.getAnnotation(McpTool.class);
                if (tool != null) {
                    tools.put(tool.name(), tool);
                }
            }
        }
        return tools;
    }

    private static Method methodFor(String toolName) {
        for (Class<?> bean : TOOL_BEANS) {
            for (Method method : bean.getDeclaredMethods()) {
                McpTool tool = method.getAnnotation(McpTool.class);
                if (tool != null && tool.name().equals(toolName)) {
                    return method;
                }
            }
        }
        throw new AssertionError("No method for tool " + toolName);
    }
}
