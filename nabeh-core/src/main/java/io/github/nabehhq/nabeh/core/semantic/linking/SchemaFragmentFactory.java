package io.github.nabehhq.nabeh.core.semantic.linking;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import io.github.nabehhq.nabeh.core.semantic.SemanticBusinessTerm;
import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import io.github.nabehhq.nabeh.core.semantic.SemanticVerifiedQuery;

/**
 * Pure factory generating indexable {@link SchemaFragment} instances from a {@link SemanticModel}. Denied columns are
 * never emitted as column fragments and never appear in table column lists.
 */
public final class SchemaFragmentFactory {

    private SchemaFragmentFactory() {
    }

    public static List<SchemaFragment> createFragments(SemanticModel model) {
        return createFragments(model, SchemaIndexOptions.DEFAULT);
    }

    public static List<SchemaFragment> createFragments(SemanticModel model, SchemaIndexOptions options) {
        Objects.requireNonNull(model, "model must not be null");
        Objects.requireNonNull(options, "options must not be null");

        String catalog = model.catalog().trim();
        List<SchemaFragment> fragments = new ArrayList<>();

        // 1. Tables and Columns
        for (SemanticTable table : model.tables()) {
            if (table.name().isBlank()) {
                continue;
            }

            // Table fragment
            List<String> nonDeniedCols = table.columns().stream().map(SemanticColumn::name)
                    .filter(name -> !table.isColumnDenied(name)).toList();

            StringBuilder tableSb = new StringBuilder();
            tableSb.append("table ").append(table.name()).append("\n");
            if (!table.description().isBlank()) {
                tableSb.append("description: ").append(table.description()).append("\n");
            }
            if (!table.synonyms().isEmpty()) {
                tableSb.append("synonyms: ").append(String.join(", ", table.synonyms())).append("\n");
            }
            if (!nonDeniedCols.isEmpty()) {
                tableSb.append("columns: ").append(String.join(", ", nonDeniedCols)).append("\n");
            }

            String tableText = tableSb.toString().trim();
            if (!tableText.isBlank()) {
                String id = buildId(catalog, SchemaFragmentKind.TABLE, table.name(), "-", "-");
                fragments.add(new SchemaFragment(id, SchemaFragmentKind.TABLE, tableText, table.name(), "", "", ""));
            }

            // Column fragments
            for (SemanticColumn col : table.columns()) {
                if (col.name().isBlank() || table.isColumnDenied(col.name())) {
                    continue;
                }

                StringBuilder colSb = new StringBuilder();
                colSb.append("column ").append(table.name()).append(".").append(col.name()).append(" (")
                        .append(col.type()).append(")\n");

                if (col.description() != null && !col.description().isBlank()) {
                    colSb.append("description: ").append(col.description()).append("\n");
                }
                if (col.enums() != null && !col.enums().isEmpty()) {
                    colSb.append("enum: ").append(String.join(", ", col.enums())).append("\n");
                }
                if (options.indexSamples() && col.samples() != null && !col.samples().isEmpty()) {
                    colSb.append("samples: ").append(String.join(", ", col.samples())).append("\n");
                }
                if (col.unit() != null && !col.unit().isBlank()) {
                    colSb.append("unit: ").append(col.unit()).append("\n");
                }
                if (!table.description().isBlank()) {
                    colSb.append("table: ").append(table.description()).append("\n");
                }
                if (!table.synonyms().isEmpty()) {
                    colSb.append("table synonyms: ").append(String.join(", ", table.synonyms())).append("\n");
                }

                String colText = colSb.toString().trim();
                if (!colText.isBlank()) {
                    String id = buildId(catalog, SchemaFragmentKind.COLUMN, table.name(), col.name(), "-");
                    fragments.add(new SchemaFragment(id, SchemaFragmentKind.COLUMN, colText, table.name(), col.name(),
                            "", ""));
                }
            }
        }

        // 2. Business Terms
        for (SemanticBusinessTerm term : model.businessTerms()) {
            if (term.term().isBlank()) {
                continue;
            }

            StringBuilder termSb = new StringBuilder();
            termSb.append("business term: ").append(term.term()).append("\n");
            if (term.synonyms() != null && !term.synonyms().isEmpty()) {
                termSb.append("synonyms: ").append(String.join(", ", term.synonyms())).append("\n");
            }
            if (term.definition() != null && !term.definition().isBlank()) {
                termSb.append("definition: ").append(term.definition()).append("\n");
            }

            String termText = termSb.toString().trim();
            if (!termText.isBlank()) {
                String hash = sha256Hex16(term.term().trim());
                String id = buildId(catalog, SchemaFragmentKind.BUSINESS_TERM, "-", "-", hash);
                fragments.add(
                        new SchemaFragment(id, SchemaFragmentKind.BUSINESS_TERM, termText, "", "", term.term(), ""));
            }
        }

        // 3. Verified Queries
        for (SemanticVerifiedQuery vq : model.verifiedQueries()) {
            if (vq.question().isBlank()) {
                continue;
            }

            // Do not embed SQL body (D9)
            String vqText = "verified question: " + vq.question().trim();
            String hash = sha256Hex16(vq.question().trim());
            String id = buildId(catalog, SchemaFragmentKind.VERIFIED_QUERY, "-", "-", hash);
            fragments.add(new SchemaFragment(id, SchemaFragmentKind.VERIFIED_QUERY, vqText, "", "", "", vq.question()));
        }

        return Collections.unmodifiableList(fragments);
    }

    public static String buildId(String catalog, SchemaFragmentKind kind, String table, String column, String hash) {
        return "nabeh-schema:" + catalog + ":" + kind.name() + ":" + table + ":" + column + ":" + hash;
    }

    public static String sha256Hex16(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                String hex = Integer.toHexString(0xff & hash[i]);
                if (hex.length() == 1) {
                    hexString.append('0');
                }
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
