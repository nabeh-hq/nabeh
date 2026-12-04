package io.github.nabehhq.nabeh.core.semantic;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import io.github.nabehhq.nabeh.api.SemanticLayerException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Loads and strictly validates YAML semantic layer specifications.
 */
public class SemanticModelLoader {

    private final YAMLMapper yamlMapper;

    public SemanticModelLoader() {
        this.yamlMapper = YAMLMapper.builder().disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).build();
    }

    public SemanticModel load(String yaml) {
        Objects.requireNonNull(yaml, "yaml content must not be null");
        try {
            SemanticModel model = yamlMapper.readValue(yaml, SemanticModel.class);
            validate(model);
            return model;
        } catch (SemanticLayerException e) {
            throw e;
        } catch (Exception e) {
            throw new SemanticLayerException("Failed to parse semantic layer YAML: " + e.getMessage(), e);
        }
    }

    public SemanticModel load(InputStream inputStream) {
        Objects.requireNonNull(inputStream, "inputStream must not be null");
        try {
            SemanticModel model = yamlMapper.readValue(inputStream, SemanticModel.class);
            validate(model);
            return model;
        } catch (SemanticLayerException e) {
            throw e;
        } catch (Exception e) {
            throw new SemanticLayerException("Failed to parse semantic layer YAML from input stream: " + e.getMessage(),
                    e);
        }
    }

    public SemanticModel load(Reader reader) {
        Objects.requireNonNull(reader, "reader must not be null");
        try {
            SemanticModel model = yamlMapper.readValue(reader, SemanticModel.class);
            validate(model);
            return model;
        } catch (SemanticLayerException e) {
            throw e;
        } catch (Exception e) {
            throw new SemanticLayerException("Failed to parse semantic layer YAML from reader: " + e.getMessage(), e);
        }
    }

    public SemanticModel load(Path path) {
        Objects.requireNonNull(path, "path must not be null");
        if (!Files.exists(path)) {
            throw new SemanticLayerException("Semantic layer file does not exist: " + path);
        }
        try (InputStream in = Files.newInputStream(path)) {
            return load(in);
        } catch (IOException e) {
            throw new SemanticLayerException("Failed to read semantic layer file at: " + path, e);
        }
    }

    /**
     * Validates structural integrity and relationship consistency of the model.
     */
    public void validate(SemanticModel model) {
        if (model == null) {
            throw new SemanticLayerException("Semantic model root object is null");
        }

        if (model.version() != 1) {
            throw new SemanticLayerException(
                    "Unsupported semantic layer version: " + model.version() + " (expected version 1)");
        }

        if (model.catalog() == null || model.catalog().isBlank()) {
            throw new SemanticLayerException("Semantic layer 'catalog' must not be blank");
        }

        if (model.dialect() == null || model.dialect().isBlank()) {
            throw new SemanticLayerException("Semantic layer 'dialect' must not be blank");
        }

        if (model.tables() == null || model.tables().isEmpty()) {
            throw new SemanticLayerException("Semantic layer must declare at least one table");
        }

        Set<String> declaredTableNames = new HashSet<>();
        for (SemanticTable table : model.tables()) {
            if (table.name() == null || table.name().isBlank()) {
                throw new SemanticLayerException("Semantic table must have a non-blank name");
            }
            String lowerName = table.name().toLowerCase();
            if (!declaredTableNames.add(lowerName)) {
                throw new SemanticLayerException(
                        "Duplicate table declaration found in semantic layer: '" + table.name() + "'");
            }

            if (table.columns() == null || table.columns().isEmpty()) {
                throw new SemanticLayerException("Table '" + table.name() + "' must declare at least one column");
            }

            Set<String> declaredColNames = new HashSet<>();
            for (SemanticColumn column : table.columns()) {
                if (column.name() == null || column.name().isBlank()) {
                    throw new SemanticLayerException(
                            "Table '" + table.name() + "' contains a column with an empty name");
                }
                String lowerCol = column.name().toLowerCase();
                if (!declaredColNames.add(lowerCol)) {
                    throw new SemanticLayerException(
                            "Duplicate column '" + column.name() + "' declared in table '" + table.name() + "'");
                }
            }
        }

        // Validate joins target valid declared tables and have non-empty conditions
        for (SemanticTable table : model.tables()) {
            for (SemanticJoin join : table.joins()) {
                if (join.to() == null || join.to().isBlank()) {
                    throw new SemanticLayerException(
                            "Join in table '" + table.name() + "' must specify target 'to' table");
                }
                if (!declaredTableNames.contains(join.to().toLowerCase())) {
                    throw new SemanticLayerException(
                            "Join in table '" + table.name() + "' references undeclared table '" + join.to() + "'");
                }
                if (join.on() == null || join.on().isBlank()) {
                    throw new SemanticLayerException("Join in table '" + table.name() + "' targeting '" + join.to()
                            + "' has an empty 'on' expression");
                }
            }
        }

        // Validate limits
        if (model.settings().defaultLimit() <= 0) {
            throw new SemanticLayerException(
                    "settings.defaultLimit must be positive: " + model.settings().defaultLimit());
        }
        if (model.settings().maxLimit() < model.settings().defaultLimit()) {
            throw new SemanticLayerException("settings.maxLimit (" + model.settings().maxLimit()
                    + ") cannot be less than defaultLimit (" + model.settings().defaultLimit() + ")");
        }
    }
}
