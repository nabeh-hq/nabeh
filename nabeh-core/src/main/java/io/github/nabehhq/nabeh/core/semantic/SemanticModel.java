package io.github.nabehhq.nabeh.core.semantic;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Immutable root representation of the Nabeh semantic layer.
 */
public record SemanticModel(@JsonProperty("nabeh-semantic-layer-version") int version, String catalog, String dialect,
        List<SemanticTable> tables, List<SemanticVerifiedQuery> verifiedQueries,
        List<SemanticBusinessTerm> businessTerms, SemanticSettings settings) {
    public SemanticModel {
        catalog = catalog != null ? catalog.trim() : "";
        dialect = dialect != null ? dialect.trim().toLowerCase() : "h2";
        tables = tables != null ? List.copyOf(tables) : List.of();
        verifiedQueries = verifiedQueries != null ? List.copyOf(verifiedQueries) : List.of();
        businessTerms = businessTerms != null ? List.copyOf(businessTerms) : List.of();
        settings = settings != null ? settings : new SemanticSettings();
    }

    public Optional<SemanticTable> findTable(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return Optional.empty();
        }
        String normalized = tableName.trim();
        for (SemanticTable table : tables) {
            if (table.name().equalsIgnoreCase(normalized)) {
                return Optional.of(table);
            }
        }
        return Optional.empty();
    }

    public boolean isTableAllowed(String tableName) {
        return findTable(tableName).isPresent();
    }

    public boolean isColumnDenied(String tableName, String columnName) {
        return findTable(tableName).map(t -> t.isColumnDenied(columnName)).orElse(false);
    }

    public Set<String> tableNames() {
        Set<String> names = new LinkedHashSet<>();
        for (SemanticTable table : tables) {
            names.add(table.name());
        }
        return Collections.unmodifiableSet(names);
    }
}
