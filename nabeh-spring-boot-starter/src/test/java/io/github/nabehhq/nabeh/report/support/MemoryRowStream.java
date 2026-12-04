package io.github.nabehhq.nabeh.report.support;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.executor.RowStream;

/**
 * List-backed {@link RowStream} for renderer tests. Column values are supplied as Java objects so the renderer's
 * runtime-type checks are exercised exactly as they would be against a JDBC driver.
 */
public final class MemoryRowStream implements RowStream {

    private final List<String> labels;
    private final List<String> typeNames;
    private final List<List<Object>> rows;
    private int cursor = -1;

    public MemoryRowStream(List<String> labels, List<? extends List<?>> rows) {
        this(labels, labels.stream().map(ignored -> "VARCHAR").toList(), rows);
    }

    public MemoryRowStream(List<String> labels, List<String> typeNames, List<? extends List<?>> rows) {
        this.labels = List.copyOf(labels);
        this.typeNames = List.copyOf(typeNames);
        this.rows = rows.stream().map(row -> {
            List<Object> copy = new ArrayList<>(row.size());
            copy.addAll(row);
            return copy;
        }).toList();
        if (this.typeNames.size() != this.labels.size()) {
            throw new IllegalArgumentException("typeNames must match labels");
        }
        for (List<Object> row : this.rows) {
            if (row.size() != labels.size()) {
                throw new IllegalArgumentException("row width must match labels");
            }
        }
    }

    @Override
    public boolean next() {
        cursor++;
        return cursor < rows.size();
    }

    @Override
    public int columnCount() {
        return labels.size();
    }

    @Override
    public String columnLabel(int index) {
        return labels.get(index - 1);
    }

    @Override
    public String columnTypeName(int index) {
        return typeNames.get(index - 1);
    }

    @Override
    public @Nullable Object getObject(int index) throws SQLException {
        if (cursor < 0 || cursor >= rows.size()) {
            throw new SQLException("No current row");
        }
        return rows.get(cursor).get(index - 1);
    }

    @Override
    public void close() {
        // no-op
    }
}
