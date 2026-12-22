package io.github.nabehhq.nabeh.core.semantic;

import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.core.i18n.LanguagePacks;
import io.github.nabehhq.nabeh.core.i18n.LocaleDefinition;
import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;
import io.github.nabehhq.nabeh.core.semantic.linking.SchemaPromptSelection;
import io.github.nabehhq.nabeh.core.semantic.linking.SelectionMode;

/**
 * Renders a comprehensive, injection-resistant markdown schema block injected into the LLM system prompt.
 */
public class SchemaPromptRenderer {

    private static final Logger log = LoggerFactory.getLogger(SchemaPromptRenderer.class);
    private static final Pattern QUALIFIED_COLUMN_PATTERN = Pattern
            .compile("\\b([A-Za-z_][\\w]*)\\.([A-Za-z_][\\w]*)\\b");
    private static final String TRIMMED_NOTE = "\nNote: schema context was trimmed to fit the prompt budget. Prefer the tables and columns shown above.\n";

    private final Clock clock;
    private final int maxPromptChars;
    private final LocaleRegistry localeRegistry;
    private final LanguagePacks languagePacks;
    private final String dataLanguageTag;

    public SchemaPromptRenderer() {
        this(Clock.systemUTC(), 16_000);
    }

    public SchemaPromptRenderer(Clock clock) {
        this(clock, 16_000);
    }

    public SchemaPromptRenderer(Clock clock, int maxPromptChars) {
        this(LocaleRegistry.loadDefault(), LanguagePacks.loadDefault(), null, clock, maxPromptChars);
    }

    public SchemaPromptRenderer(LocaleRegistry localeRegistry, LanguagePacks languagePacks,
            @Nullable String dataLanguage, Clock clock, int maxPromptChars) {
        this.localeRegistry = Objects.requireNonNull(localeRegistry, "localeRegistry must not be null");
        this.languagePacks = Objects.requireNonNull(languagePacks, "languagePacks must not be null");
        String normalizedData = dataLanguage != null ? LocaleRegistry.normalizeTag(dataLanguage) : null;
        this.dataLanguageTag = (normalizedData != null && localeRegistry.allLocalesByTag().containsKey(normalizedData))
                ? normalizedData
                : localeRegistry.defaultLocale();
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        if (maxPromptChars < 1000) {
            throw new IllegalArgumentException("maxPromptChars must be >= 1000");
        }
        this.maxPromptChars = maxPromptChars;
    }

    public String render(SemanticModel model) {
        Objects.requireNonNull(model, "model must not be null");
        return render(model, SchemaPromptSelection.full(model), null);
    }

    public String render(SemanticModel model, SchemaPromptSelection selection) {
        return render(model, selection, null);
    }

    public String render(SemanticModel model, SchemaPromptSelection selection, @Nullable String questionLanguage) {
        Objects.requireNonNull(model, "model must not be null");
        Objects.requireNonNull(selection, "selection must not be null");

        RenderOptions renderOpts = new RenderOptions(true, // showCatalogDescriptions
                Integer.MAX_VALUE, // catalogMaxEntries
                true, // showNonHitColumnDescriptions
                true, // showNonHitSamplesAndEnums
                Integer.MAX_VALUE, // maxVqSqlBodies
                Set.of(), // demotedTables
                true // showDenseSamplesAndEnums
        );

        String initial = renderInternal(model, selection, renderOpts, questionLanguage);
        if (initial.length() <= maxPromptChars) {
            return initial;
        }

        // Apply budget trim drop stages progressively
        selection.setTrimmed(true);

        // Stage 1: Catalog-index descriptions (keep names)
        renderOpts = renderOpts.withShowCatalogDescriptions(false);
        String candidate = renderInternal(model, selection, renderOpts, questionLanguage) + TRIMMED_NOTE;
        if (candidate.length() <= maxPromptChars) {
            return candidate;
        }

        // Stage 2: Catalog-index entries past first 20 replaced by remaining count
        renderOpts = renderOpts.withCatalogMaxEntries(20);
        candidate = renderInternal(model, selection, renderOpts, questionLanguage) + TRIMMED_NOTE;
        if (candidate.length() <= maxPromptChars) {
            return candidate;
        }

        // Stage 3: Column descriptions on non-dense, non-PK, non-join-key columns
        renderOpts = renderOpts.withShowNonHitColumnDescriptions(false);
        candidate = renderInternal(model, selection, renderOpts, questionLanguage) + TRIMMED_NOTE;
        if (candidate.length() <= maxPromptChars) {
            return candidate;
        }

        // Stage 4: Samples and enums on non-dense columns
        renderOpts = renderOpts.withShowNonHitSamplesAndEnums(false);
        candidate = renderInternal(model, selection, renderOpts, questionLanguage) + TRIMMED_NOTE;
        if (candidate.length() <= maxPromptChars) {
            return candidate;
        }

        // Stage 5: Verified query SQL bodies past the first example
        renderOpts = renderOpts.withMaxVqSqlBodies(1);
        candidate = renderInternal(model, selection, renderOpts, questionLanguage) + TRIMMED_NOTE;
        if (candidate.length() <= maxPromptChars) {
            return candidate;
        }

        // Stage 6: Lowest-score non-structural tables moved to catalog index
        Set<String> demoted = new LinkedHashSet<>();
        List<String> nonStructuralTables = selection.selectedTableNames().stream()
                .filter(t -> !selection.structuralBridgeTables().contains(t))
                .sorted(Comparator.comparingDouble(t -> selection.tableScores().getOrDefault(t, 0.0))).toList();

        for (String t : nonStructuralTables) {
            if (selection.selectedTableNames().size() - demoted.size() <= 1) {
                break; // keep at least 1 table
            }
            demoted.add(t);
            candidate = renderInternal(model, selection, renderOpts.withDemotedTables(demoted), questionLanguage)
                    + TRIMMED_NOTE;
            if (candidate.length() <= maxPromptChars) {
                return candidate;
            }
        }
        renderOpts = renderOpts.withDemotedTables(demoted);

        // Stage 7: Structural bridges moved to catalog index
        List<String> bridges = selection.structuralBridgeTables().stream()
                .sorted(Comparator.comparingDouble(t -> selection.tableScores().getOrDefault(t, 0.0))).toList();
        for (String b : bridges) {
            demoted.add(b);
            candidate = renderInternal(model, selection, renderOpts.withDemotedTables(demoted), questionLanguage)
                    + TRIMMED_NOTE;
            if (candidate.length() <= maxPromptChars) {
                return candidate;
            }
        }
        renderOpts = renderOpts.withDemotedTables(demoted);

        // Stage 8: Samples on dense-hit columns (last optional drop)
        log.warn("Prompt budget floor requires dropping dense-hit samples and enums");
        renderOpts = renderOpts.withShowDenseSamplesAndEnums(false);
        candidate = renderInternal(model, selection, renderOpts, questionLanguage) + TRIMMED_NOTE;
        if (candidate.length() <= maxPromptChars) {
            return candidate;
        }

        log.warn("Prompt floor exceeded maxPromptChars ({}); rendering floor without further truncation",
                maxPromptChars);
        return candidate;
    }

    public String renderTemporalContext(@Nullable String timezone) {
        ZoneId zoneId = resolveZoneId(timezone);
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(zoneId));
        String formattedNow = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ENGLISH));
        String formattedDate = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ENGLISH));
        return "- Current Timestamp: `" + formattedNow + "`\n- Current Date: `" + formattedDate + "`";
    }

    public ZoneId resolveZoneId(@Nullable String timezone) {
        if (timezone != null && !timezone.isBlank()) {
            try {
                return ZoneId.of(timezone.trim());
            } catch (Exception e) {
                return ZoneId.of("UTC");
            }
        }
        return ZoneId.of("UTC");
    }

    private String renderInternal(SemanticModel model, SchemaPromptSelection selection, RenderOptions opts,
            @Nullable String questionLanguage) {
        StringBuilder sb = new StringBuilder(2048);
        LocaleDefinition dataDef = localeRegistry.allLocalesByTag().get(dataLanguageTag);
        String dataLanguageName = dataDef != null ? dataDef.englishName() : dataLanguageTag;

        // 1. Dialect Header (static prefix to maximize LLM KV cache hits)
        sb.append("### 1. ENVIRONMENT & DIALECT CONTEXT\n");
        sb.append("- Target SQL Dialect: `").append(model.dialect().toUpperCase(Locale.ENGLISH)).append("`\n");
        sb.append("- Target Catalog: `").append(model.catalog()).append("`\n\n");

        sb.append("#### Dialect Cheat Sheet (").append(model.dialect().toUpperCase(Locale.ENGLISH)).append("):\n");
        appendDialectCheatSheet(sb, model.dialect());
        sb.append("\n");

        // 2. Language & Translation Rules (driven by LocaleRegistry + LanguagePacks)
        sb.append("### 2. LANGUAGE & DATA STORAGE RULES\n");
        sb.append(
                "- **Data Storage Language**: Text, status codes, city names, categories, and string literals in the database are stored in **")
                .append(dataLanguageName).append("** (`").append(dataLanguageTag).append("`).\n");
        String packRules = languagePacks.plannerPromptRules(questionLanguage);
        if (!packRules.isBlank()) {
            sb.append(packRules).append("\n");
        }
        sb.append(
                "- **Case-Insensitive Filters**: Unless exact case is certain, prefer case-insensitive string comparisons according to the dialect cheat sheet.\n\n");

        // 3. Execution & Safety Constraints
        sb.append("### 3. SAFETY & QUERY CONSTRAINTS\n");
        sb.append("- Generate ONLY a single, valid `SELECT` statement (or `WITH ... SELECT`).\n");
        sb.append(
                "- NEVER execute data modification (no `INSERT`, `UPDATE`, `DELETE`, `DROP`, `ALTER`, `TRUNCATE`, `CREATE`).\n");
        sb.append("- NEVER use stacked statements or semicolons (`;`).\n");
        sb.append("- Only query tables declared in the schema below.\n");
        sb.append(
                "- For multi-row list queries, include a deterministic ORDER BY clause (with a primary key tie-breaker when sorting by non-unique columns such as dates or statuses).\n");
        sb.append("- Default result limit is ").append(model.settings().defaultLimit())
                .append(" rows; maximum allowed limit is ").append(model.settings().maxLimit()).append(" rows.\n\n");

        // Effective expanded tables after demotions
        Set<String> effectiveTables = new LinkedHashSet<>(selection.selectedTableNames());
        effectiveTables.removeAll(opts.demotedTables());

        Set<String> joinKeyColumns = findJoinKeyColumns(model, effectiveTables);

        // 4. Schema: Tables, Columns, Joins
        sb.append("### 4. DATABASE SCHEMA\n");
        for (SemanticTable table : model.tables()) {
            if (!effectiveTables.contains(table.name())) {
                continue;
            }

            sb.append("#### Table: `").append(table.name()).append("`\n");
            if (!table.description().isBlank()) {
                sb.append("Description: ").append(table.description()).append("\n");
            }
            if (!table.synonyms().isEmpty()) {
                sb.append("Synonyms / Business names: ").append(String.join(", ", table.synonyms())).append("\n");
            }

            sb.append("Columns:\n");
            List<String> colNames = selection.selectedColumnsByTable().getOrDefault(table.name(), List.of());
            for (String colName : colNames) {
                if (table.isColumnDenied(colName)) {
                    continue;
                }
                SemanticColumn col = table.findColumn(colName).orElse(null);
                if (col == null) {
                    continue;
                }

                boolean isDense = selection.denseColumns().contains(table.name() + "." + col.name());
                boolean isPk = col.pk();
                boolean isJoinKey = joinKeyColumns.contains(table.name() + "." + col.name());

                sb.append("- `").append(col.name()).append("` (").append(col.type()).append(")");
                if (col.pk()) {
                    sb.append(" [PK]");
                }

                boolean showDesc = opts.showNonHitColumnDescriptions() || isDense || isPk || isJoinKey;
                if (showDesc && col.description() != null && !col.description().isBlank()) {
                    sb.append(" - ").append(col.description());
                }

                boolean showEnumsAndSamples = isDense ? opts.showDenseSamplesAndEnums()
                        : opts.showNonHitSamplesAndEnums();
                if (showEnumsAndSamples) {
                    if (!col.enums().isEmpty()) {
                        sb.append(" | Allowed values: [").append(String.join(", ", col.enums())).append("]");
                    }
                    if (!col.samples().isEmpty()) {
                        sb.append(" | Sample values (").append(dataLanguageName).append("): [")
                                .append(String.join(", ", col.samples().stream().map(s -> "\"" + s + "\"").toList()))
                                .append("]");
                    }
                }

                if (col.unit() != null && !col.unit().isBlank()) {
                    sb.append(" | Unit: ").append(col.unit());
                }
                sb.append("\n");
            }

            // In FULL mode, render all declared joins. In LINKED/COMPACT, render only when both ends are in effective
            // tables.
            List<SemanticJoin> validJoins = selection.mode() == SelectionMode.FULL ? table.joins()
                    : table.joins().stream().filter(j -> effectiveTables.contains(j.to())).toList();

            if (!validJoins.isEmpty()) {
                sb.append("Relationships / Joins:\n");
                for (SemanticJoin join : validJoins) {
                    sb.append("- Join with `").append(join.to()).append("` (").append(join.type()).append("): `")
                            .append(join.on()).append("`\n");
                }
            }
            sb.append("\n");
        }

        // 4b. Catalog Index
        if (selection.mode() != SelectionMode.FULL) {
            List<String> unexpanded = new ArrayList<>(selection.catalogIndexTableNames());
            unexpanded.addAll(opts.demotedTables());

            if (!unexpanded.isEmpty()) {
                sb.append("### 4b. OTHER TABLES (names only — columns not shown)\n");
                int displayed = 0;
                int remaining = selection.catalogIndexRemainingCount();

                for (String tName : unexpanded) {
                    if (displayed < opts.catalogMaxEntries()) {
                        SemanticTable t = model.findTable(tName).orElse(null);
                        if (t != null) {
                            String desc = firstLine(t.description(), 120);
                            if (opts.showCatalogDescriptions() && !desc.isBlank()) {
                                sb.append("- `").append(t.name()).append("`: ").append(desc).append("\n");
                            } else {
                                sb.append("- `").append(t.name()).append("`\n");
                            }
                            displayed++;
                        }
                    } else {
                        remaining++;
                    }
                }

                if (remaining > 0) {
                    sb.append("- … and ").append(remaining).append(" more tables not listed\n");
                }
                sb.append("\n");
            }
        }

        // 5. Business Terms Glossary
        if (!selection.selectedTerms().isEmpty()) {
            sb.append("### 5. BUSINESS GLOSSARY & CALCULATIONS\n");
            for (String termName : selection.selectedTerms()) {
                for (SemanticBusinessTerm term : model.businessTerms()) {
                    if (term.term().equals(termName)) {
                        sb.append("- **").append(term.term()).append("**");
                        if (!term.synonyms().isEmpty()) {
                            sb.append(" (aka ").append(String.join(", ", term.synonyms())).append(")");
                        }
                        sb.append(": ").append(term.definition()).append("\n");
                        break;
                    }
                }
            }
            sb.append("\n");
        }

        // 6. Verified Queries (include in COMPACT so exact chip questions keep their golden SQL)
        if (!selection.selectedVerifiedQuestions().isEmpty()) {
            sb.append("### 6. VERIFIED QUERY EXAMPLES\n");
            int vqCount = 0;
            for (String q : selection.selectedVerifiedQuestions()) {
                for (SemanticVerifiedQuery vq : model.verifiedQueries()) {
                    if (vq.question().equals(q)) {
                        sb.append("Question: \"").append(vq.question()).append("\"\n");
                        if (vqCount < opts.maxVqSqlBodies()) {
                            sb.append("```sql\n").append(vq.sql()).append("\n```\n\n");
                        } else {
                            sb.append("\n");
                        }
                        vqCount++;
                        break;
                    }
                }
            }
        }

        return sb.toString();
    }

    private static String firstLine(String text, int maxChars) {
        if (text == null || text.isBlank()) {
            return "";
        }
        int newline = text.indexOf('\n');
        String line = newline >= 0 ? text.substring(0, newline) : text;
        line = line.trim();
        if (line.length() > maxChars) {
            line = line.substring(0, maxChars).trim();
        }
        return line;
    }

    private static Set<String> findJoinKeyColumns(SemanticModel model, Set<String> expandedTables) {
        Set<String> joinCols = new HashSet<>();
        for (SemanticTable table : model.tables()) {
            if (!expandedTables.contains(table.name())) {
                continue;
            }
            for (SemanticJoin join : table.joins()) {
                if (!expandedTables.contains(join.to())) {
                    continue;
                }
                Matcher matcher = QUALIFIED_COLUMN_PATTERN.matcher(join.on());
                while (matcher.find()) {
                    String tbl = matcher.group(1);
                    String col = matcher.group(2);
                    if (expandedTables.contains(tbl)) {
                        joinCols.add(tbl + "." + col);
                    }
                }
            }
        }
        return joinCols;
    }

    private void appendDialectCheatSheet(StringBuilder sb, String dialect) {
        String lower = dialect.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "postgres", "postgresql" -> {
                sb.append(
                        "  - Date math: `CURRENT_DATE`, `NOW() - INTERVAL '30 days'`, `date_trunc('month', <date_column>)`\n");
                sb.append("  - Case-insensitive string matching: `column ILIKE '%value%'`\n");
                sb.append("  - Limit: `LIMIT n`\n");
                sb.append("  - Never invent column names such as created_at; use only columns listed in the schema.\n");
            }
            case "mysql", "mariadb" -> {
                sb.append(
                        "  - Date math: `CURDATE()`, `DATE_SUB(NOW(), INTERVAL 30 DAY)`, `DATE_FORMAT(<date_column>, '%Y-%m')`\n");
                sb.append("  - Case-insensitive string matching: `column LIKE '%value%'`\n");
                sb.append("  - Limit: `LIMIT n`\n");
                sb.append(
                        "  - Aggregation rule: When aggregating alongside non-aggregated columns, ALWAYS include all non-aggregated select columns in a GROUP BY clause (required by MySQL sql_mode=only_full_group_by).\n");
                sb.append("  - Never invent column names such as created_at; use only columns listed in the schema.\n");
            }
            case "sqlserver", "mssql" -> {
                sb.append("  - Date math: `CAST(GETDATE() AS DATE)`, `DATEADD(day, -30, GETDATE())`\n");
                sb.append("  - Case-insensitive string matching: `column LIKE '%value%'`\n");
                sb.append("  - Limit: `TOP n` or `OFFSET 0 ROWS FETCH NEXT n ROWS ONLY`\n");
            }
            case "oracle" -> {
                sb.append("  - Date math: `TRUNC(SYSDATE)`, `SYSDATE - 30`, `ADD_MONTHS(SYSDATE, -1)`\n");
                sb.append("  - Case-insensitive string matching: `UPPER(column) LIKE UPPER('%value%')`\n");
                sb.append("  - Limit: `FETCH FIRST n ROWS ONLY`\n");
            }
            default -> { // H2 and generic standard ANSI SQL
                sb.append(
                        "  - Date math: `CURRENT_DATE`, `DATEADD('day', -30, CURRENT_DATE)`, `TIMESTAMP '2026-10-01 00:00:00'`\n");
                sb.append(
                        "  - Case-insensitive string matching: `LOWER(column) LIKE LOWER('%value%')` or `column ILIKE '%value%'`\n");
                sb.append("  - Limit: `LIMIT n`\n");
            }
        }
    }

    private record RenderOptions(boolean showCatalogDescriptions, int catalogMaxEntries,
            boolean showNonHitColumnDescriptions, boolean showNonHitSamplesAndEnums, int maxVqSqlBodies,
            Set<String> demotedTables, boolean showDenseSamplesAndEnums) {
        RenderOptions withShowCatalogDescriptions(boolean show) {
            return new RenderOptions(show, catalogMaxEntries, showNonHitColumnDescriptions, showNonHitSamplesAndEnums,
                    maxVqSqlBodies, demotedTables, showDenseSamplesAndEnums);
        }

        RenderOptions withCatalogMaxEntries(int max) {
            return new RenderOptions(showCatalogDescriptions, max, showNonHitColumnDescriptions,
                    showNonHitSamplesAndEnums, maxVqSqlBodies, demotedTables, showDenseSamplesAndEnums);
        }

        RenderOptions withShowNonHitColumnDescriptions(boolean show) {
            return new RenderOptions(showCatalogDescriptions, catalogMaxEntries, show, showNonHitSamplesAndEnums,
                    maxVqSqlBodies, demotedTables, showDenseSamplesAndEnums);
        }

        RenderOptions withShowNonHitSamplesAndEnums(boolean show) {
            return new RenderOptions(showCatalogDescriptions, catalogMaxEntries, showNonHitColumnDescriptions, show,
                    maxVqSqlBodies, demotedTables, showDenseSamplesAndEnums);
        }

        RenderOptions withMaxVqSqlBodies(int max) {
            return new RenderOptions(showCatalogDescriptions, catalogMaxEntries, showNonHitColumnDescriptions,
                    showNonHitSamplesAndEnums, max, demotedTables, showDenseSamplesAndEnums);
        }

        RenderOptions withDemotedTables(Set<String> demoted) {
            return new RenderOptions(showCatalogDescriptions, catalogMaxEntries, showNonHitColumnDescriptions,
                    showNonHitSamplesAndEnums, maxVqSqlBodies, demoted, showDenseSamplesAndEnums);
        }

        RenderOptions withShowDenseSamplesAndEnums(boolean show) {
            return new RenderOptions(showCatalogDescriptions, catalogMaxEntries, showNonHitColumnDescriptions,
                    showNonHitSamplesAndEnums, maxVqSqlBodies, demotedTables, show);
        }
    }
}
