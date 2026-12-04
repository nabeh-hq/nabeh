package io.github.nabehhq.nabeh.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticJoin;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

/**
 * Builds the catalog view shared by the chat API and MCP schema tools. Columns listed in {@code denyColumns} are
 * omitted.
 */
public final class SanitizedSchemaFactory {

    public SanitizedSchemaResponse build(SemanticModel model) {
        Objects.requireNonNull(model, "model must not be null");
        List<SanitizedTableDto> sanitizedTables = new ArrayList<>();
        for (SemanticTable table : model.tables()) {
            var safeColumns = table.columns().stream().filter(column -> !table.isColumnDenied(column.name())).toList();
            sanitizedTables.add(new SanitizedTableDto(table.name(), table.description(), table.synonyms(), safeColumns,
                    table.joins()));
        }
        SanitizedSchemaResponse response = new SanitizedSchemaResponse(model.catalog(), model.dialect(),
                sanitizedTables, model.verifiedQueries(), model.businessTerms(), "");
        return new SanitizedSchemaResponse(response.catalog(), response.dialect(), response.tables(),
                response.verifiedQueries(), response.businessTerms(), schemaVersion(response));
    }

    /**
     * SHA-256 over the sanitized payload and dialect. Computed from the sanitized data, never the raw model, so a
     * denied column cannot influence the published version.
     */
    static String schemaVersion(SanitizedSchemaResponse response) {
        StringBuilder canonical = new StringBuilder(1024);
        canonical.append(response.catalog()).append('\u0000').append(response.dialect()).append('\u0000');
        for (SanitizedTableDto table : response.tables()) {
            canonical.append("T:").append(table.name()).append('\u0000').append(table.description()).append('\u0000')
                    .append(String.join(",", table.synonyms())).append('\u0000');
            for (SemanticColumn column : table.columns()) {
                canonical.append("C:").append(column.name()).append('\u0000').append(column.type()).append('\u0000')
                        .append(column.pk()).append('\u0000').append(column.description()).append('\u0000')
                        .append(String.join(",", column.enums())).append('\u0000')
                        .append(String.join(",", column.samples())).append('\u0000').append(column.unit())
                        .append('\u0000');
            }
            for (SemanticJoin join : table.joins()) {
                canonical.append("J:").append(join.to()).append('\u0000').append(join.type()).append('\u0000')
                        .append(join.on()).append('\u0000');
            }
        }
        for (SemanticVerifiedQuery query : response.verifiedQueries()) {
            canonical.append("Q:").append(query.question()).append('\u0000').append(query.sql()).append('\u0000');
        }
        for (SemanticBusinessTerm term : response.businessTerms()) {
            canonical.append("B:").append(term.term()).append('\u0000').append(String.join(",", term.synonyms()))
                    .append('\u0000').append(term.definition()).append('\u0000');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JVM", e);
        }
    }
}
