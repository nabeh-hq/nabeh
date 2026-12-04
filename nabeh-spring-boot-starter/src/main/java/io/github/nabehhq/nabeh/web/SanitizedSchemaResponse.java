package io.github.nabehhq.nabeh.web;

import java.util.List;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

/**
 * Sanitized semantic layer summary for the embedded chat UI sidebar and MCP schema tools.
 *
 * @param schemaVersion
 *            content hash of the sanitized catalog + dialect; stable until the semantic model or sanitizer output
 *            changes
 */
public record SanitizedSchemaResponse(String catalog, String dialect, List<SanitizedTableDto> tables,
        List<SemanticVerifiedQuery> verifiedQueries, List<SemanticBusinessTerm> businessTerms, String schemaVersion) {
    public SanitizedSchemaResponse {
        tables = List.copyOf(tables);
        verifiedQueries = List.copyOf(verifiedQueries);
        businessTerms = List.copyOf(businessTerms);
        schemaVersion = schemaVersion != null ? schemaVersion : "";
    }
}
