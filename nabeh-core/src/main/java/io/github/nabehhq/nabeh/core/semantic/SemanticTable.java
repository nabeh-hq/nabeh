package io.github.nabehhq.nabeh.core.semantic;

import java.util.List;
import java.util.Optional;

/**
 * Metadata for a database table declared in the semantic model.
 */
public record SemanticTable(String name, String description, List<String> synonyms, List<String> denyColumns,
        List<SemanticColumn> columns, List<SemanticJoin> joins) {
    public SemanticTable {
        name = name != null ? name.trim() : "";
        description = description != null ? description.trim() : "";
        synonyms = synonyms != null ? List.copyOf(synonyms) : List.of();
        denyColumns = denyColumns != null ? List.copyOf(denyColumns) : List.of();
        columns = columns != null ? List.copyOf(columns) : List.of();
        joins = joins != null ? List.copyOf(joins) : List.of();
    }

    public Optional<SemanticColumn> findColumn(String columnName) {
        if (columnName == null || columnName.isBlank()) {
            return Optional.empty();
        }
        for (SemanticColumn column : columns) {
            if (column.name().equalsIgnoreCase(columnName.trim())) {
                return Optional.of(column);
            }
        }
        return Optional.empty();
    }

    public boolean isColumnDenied(String columnName) {
        if (columnName == null || columnName.isBlank()) {
            return false;
        }
        String normalized = columnName.trim();
        for (String denied : denyColumns) {
            if (denied.equalsIgnoreCase(normalized)) {
                return true;
            }
        }
        return false;
    }

    public List<SemanticColumn> primaryKeys() {
        return columns.stream().filter(SemanticColumn::pk).toList();
    }
}
