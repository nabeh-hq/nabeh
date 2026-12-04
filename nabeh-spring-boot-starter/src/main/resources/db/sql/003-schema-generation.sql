-- nabeh_schema_generation table
-- Works across all dialects
CREATE TABLE IF NOT EXISTS nabeh_schema_generation (
    catalog_name VARCHAR(255) NOT NULL PRIMARY KEY,
    fingerprint VARCHAR(255) NOT NULL,
    model_id VARCHAR(255) NOT NULL,
    dimensions INTEGER NOT NULL,
    document_count INTEGER NOT NULL,
    updated_at TIMESTAMP NOT NULL
);
