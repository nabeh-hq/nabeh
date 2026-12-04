package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

/**
 * Encapsulates the schema elements selected to be rendered in the system prompt.
 */
public class SchemaPromptSelection {

    private final SelectionMode mode;
    private final Map<String, List<String>> selectedColumnsByTable;
    private final Set<String> structuralBridgeTables;
    private final List<String> selectedTerms;
    private final List<String> selectedVerifiedQuestions;
    private final List<String> catalogIndexTableNames;
    private final int catalogIndexRemainingCount;
    private final Set<String> denseColumns;
    private final Set<String> keywordOrVerifiedPullTables;
    private final Map<String, Double> tableScores;
    private volatile boolean trimmed;

    public SchemaPromptSelection(SelectionMode mode, Map<String, List<String>> selectedColumnsByTable,
            Set<String> structuralBridgeTables, List<String> selectedTerms, List<String> selectedVerifiedQuestions,
            List<String> catalogIndexTableNames, int catalogIndexRemainingCount, Set<String> denseColumns,
            Set<String> keywordOrVerifiedPullTables, Map<String, Double> tableScores, boolean trimmed) {
        this.mode = Objects.requireNonNull(mode, "mode must not be null");
        this.selectedColumnsByTable = Collections.unmodifiableMap(new LinkedHashMap<>(
                Objects.requireNonNull(selectedColumnsByTable, "selectedColumnsByTable must not be null")));
        this.structuralBridgeTables = Collections.unmodifiableSet(
                Set.copyOf(Objects.requireNonNull(structuralBridgeTables, "structuralBridgeTables must not be null")));
        this.selectedTerms = Collections
                .unmodifiableList(List.copyOf(Objects.requireNonNull(selectedTerms, "selectedTerms must not be null")));
        this.selectedVerifiedQuestions = Collections.unmodifiableList(List.copyOf(
                Objects.requireNonNull(selectedVerifiedQuestions, "selectedVerifiedQuestions must not be null")));
        this.catalogIndexTableNames = Collections.unmodifiableList(
                List.copyOf(Objects.requireNonNull(catalogIndexTableNames, "catalogIndexTableNames must not be null")));
        this.catalogIndexRemainingCount = Math.max(0, catalogIndexRemainingCount);
        this.denseColumns = Collections
                .unmodifiableSet(Set.copyOf(Objects.requireNonNull(denseColumns, "denseColumns must not be null")));
        this.keywordOrVerifiedPullTables = Collections.unmodifiableSet(Set.copyOf(
                Objects.requireNonNull(keywordOrVerifiedPullTables, "keywordOrVerifiedPullTables must not be null")));
        this.tableScores = Collections.unmodifiableMap(
                new LinkedHashMap<>(Objects.requireNonNull(tableScores, "tableScores must not be null")));
        this.trimmed = trimmed;
    }

    public static SchemaPromptSelection full(SemanticModel model) {
        Objects.requireNonNull(model, "model must not be null");
        Map<String, List<String>> columns = new LinkedHashMap<>();
        for (SemanticTable table : model.tables()) {
            List<String> nonDenied = new ArrayList<>();
            for (SemanticColumn col : table.columns()) {
                if (!table.isColumnDenied(col.name())) {
                    nonDenied.add(col.name());
                }
            }
            columns.put(table.name(), Collections.unmodifiableList(nonDenied));
        }

        List<String> terms = model.businessTerms().stream().map(SemanticBusinessTerm::term).toList();
        List<String> queries = model.verifiedQueries().stream().map(SemanticVerifiedQuery::question).toList();

        return new SchemaPromptSelection(SelectionMode.FULL, columns, Set.of(), terms, queries, List.of(), 0, Set.of(),
                Set.of(), Map.of(), false);
    }

    public SelectionMode mode() {
        return mode;
    }

    public Map<String, List<String>> selectedColumnsByTable() {
        return selectedColumnsByTable;
    }

    public List<String> selectedColumns(String tableName) {
        return selectedColumnsByTable.getOrDefault(tableName, List.of());
    }

    public Set<String> selectedTableNames() {
        return selectedColumnsByTable.keySet();
    }

    public Set<String> structuralBridgeTables() {
        return structuralBridgeTables;
    }

    public List<String> selectedTerms() {
        return selectedTerms;
    }

    public List<String> selectedVerifiedQuestions() {
        return selectedVerifiedQuestions;
    }

    public List<String> catalogIndexTableNames() {
        return catalogIndexTableNames;
    }

    public int catalogIndexRemainingCount() {
        return catalogIndexRemainingCount;
    }

    public Set<String> denseColumns() {
        return denseColumns;
    }

    public Set<String> keywordOrVerifiedPullTables() {
        return keywordOrVerifiedPullTables;
    }

    public Map<String, Double> tableScores() {
        return tableScores;
    }

    public boolean isTrimmed() {
        return trimmed;
    }

    public void setTrimmed(boolean trimmed) {
        this.trimmed = trimmed;
    }
}
