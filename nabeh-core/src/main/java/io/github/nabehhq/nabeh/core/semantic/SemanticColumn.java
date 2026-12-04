package io.github.nabehhq.nabeh.core.semantic;

import java.util.List;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Metadata for a documented column in the semantic layer.
 * <p>
 * Optional fields are omitted when absent rather than serialized as {@code null}; the generated MCP output schema types
 * them as strings/arrays but does not require them.
 */
public record SemanticColumn(String name, String type, boolean pk,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String description,
        @JsonProperty("enum") List<String> enums, List<String> samples,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String unit) {
    public SemanticColumn {
        name = name != null ? name.trim() : "";
        type = type != null ? type.trim() : "";
        enums = enums != null ? List.copyOf(enums) : List.of();
        samples = samples != null ? List.copyOf(samples) : List.of();
    }
}
