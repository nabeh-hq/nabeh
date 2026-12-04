package io.github.nabehhq.nabeh.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * JDBC-backed schema generation marker.
 */
public class JdbcSchemaGenerationMarker implements SchemaGenerationMarker {

    static final String TABLE = "nabeh_schema_generation";

    private final JdbcTemplate jdbc;

    public JdbcSchemaGenerationMarker(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public @Nullable SchemaGeneration read(String catalogName) {
        List<SchemaGeneration> rows = jdbc.query(
                "SELECT catalog_name, fingerprint, model_id, dimensions, document_count, updated_at "
                        + "FROM nabeh_schema_generation WHERE catalog_name = ?",
                (rs, rowNum) -> new SchemaGeneration(rs.getString("catalog_name"), rs.getString("fingerprint"),
                        rs.getString("model_id"), rs.getInt("dimensions"), rs.getInt("document_count"),
                        rs.getTimestamp("updated_at").getTime()),
                catalogName);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public void write(SchemaGeneration generation) {
        Timestamp updatedAt = Timestamp.from(Instant.ofEpochMilli(generation.updatedAtEpochMillis()));
        int updated = jdbc.update(
                "UPDATE nabeh_schema_generation SET fingerprint = ?, model_id = ?, dimensions = ?, "
                        + "document_count = ?, updated_at = ? WHERE catalog_name = ?",
                generation.fingerprint(), generation.modelId(), generation.dimensions(), generation.documentCount(),
                updatedAt, generation.catalogName());
        if (updated > 0) {
            return;
        }
        try {
            jdbc.update(
                    "INSERT INTO nabeh_schema_generation "
                            + "(catalog_name, fingerprint, model_id, dimensions, document_count, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?)",
                    generation.catalogName(), generation.fingerprint(), generation.modelId(), generation.dimensions(),
                    generation.documentCount(), updatedAt);
        } catch (DataIntegrityViolationException race) {
            // Another replica inserted the row between our UPDATE and INSERT.
            jdbc.update(
                    "UPDATE nabeh_schema_generation SET fingerprint = ?, model_id = ?, dimensions = ?, "
                            + "document_count = ?, updated_at = ? WHERE catalog_name = ?",
                    generation.fingerprint(), generation.modelId(), generation.dimensions(), generation.documentCount(),
                    updatedAt, generation.catalogName());
        }
    }

    @Override
    public void clear(String catalogName) {
        jdbc.update("DELETE FROM nabeh_schema_generation WHERE catalog_name = ?", catalogName);
    }
}
