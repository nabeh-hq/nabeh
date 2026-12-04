package io.github.nabehhq.nabeh.core.guard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.nabehhq.nabeh.api.SqlViolation;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.Fetch;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SelectVisitorAdapter;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.util.TablesNamesFinder;

/**
 * Production SQL Guard providing AST-based verification of candidate queries: 1. Single statement / clean parse
 * (rejecting stacked queries & injection) 2. Strict read-only statement type (rejecting DDL, DML, SELECT INTO, locking
 * clauses) 3. System catalog & dangerous function deny-list 4. CTE-aware table allow-list & column privacy rules 5.
 * Automatic LIMIT injection and bounding
 */
public class SqlGuard {

    private static final Logger log = LoggerFactory.getLogger(SqlGuard.class);

    private static final Set<String> SYSTEM_SCHEMAS = Set.of("information_schema", "pg_catalog", "sys", "mysql",
            "performance_schema");

    private static final Set<String> BUILT_IN_DENY_FUNCTIONS = Set.of(
            // Sleep / DOS
            "pg_sleep", "sleep", "waitfor", "benchmark", "pg_sleep_for", "pg_sleep_until",
            // File / OS / Remote loading / H2 exploits
            "readfile", "lo_import", "lo_export", "utl_file", "xp_cmdshell", "csvread", "file_read", "link_schema",
            "load_file", "sys_eval", "sys_exec", "shell", "runscript", "pg_read_file",
            // Privilege escalation / role manipulation
            "set_config", "pg_switch_user", "pg_has_role", "pg_is_in_role", "pg_get_userbyid",
            // Dynamic SQL execution
            "sys_executesql", "sp_executesql",
            // Extension loading / remote data sources
            "load_extension", "openquery", "openrowset", "opendatasource");

    private final SemanticModel model;
    private final int defaultLimit;
    private final int maxRows;
    private final Set<String> denyFunctions;

    public SqlGuard(SemanticModel model) {
        this(model, model.settings().defaultLimit(), model.settings().maxLimit(), Set.of());
    }

    public SqlGuard(SemanticModel model, int defaultLimit, int maxRows, Collection<String> extraDenyFunctions) {
        this.model = Objects.requireNonNull(model, "model must not be null");
        this.defaultLimit = defaultLimit > 0 ? defaultLimit : 100;
        this.maxRows = maxRows > 0 ? maxRows : 1000;

        Set<String> funcs = new HashSet<>(BUILT_IN_DENY_FUNCTIONS);
        if (extraDenyFunctions != null) {
            for (String f : extraDenyFunctions) {
                if (f != null && !f.isBlank()) {
                    funcs.add(f.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        this.denyFunctions = Set.copyOf(funcs);
    }

    public SqlGuardResult validate(String sql) {
        return validate(sql, new GuardLimits(defaultLimit, maxRows));
    }

    /**
     * Validates SQL with per-mode guard limits. When {@code limits.defaultLimit()} is {@code null} no default
     * {@code LIMIT} is injected; an explicit {@code LIMIT} above {@code limits.maxRows()} is clamped under
     * {@link LimitPolicy#CLAMP} or rejected with {@code LIMIT_EXCEEDS_CAP} under {@link LimitPolicy#REJECT}. Overflow
     * beyond the cap is detected by the executor's {@code setMaxRows(maxRows + 1)} and row counter.
     */
    public SqlGuardResult validate(String sql, GuardLimits limits) {
        if (sql == null || sql.isBlank()) {
            return logRejection(sql,
                    SqlGuardResult.failure(new SqlViolation("EMPTY_SQL", "SQL statement must not be empty")));
        }

        String sanitizedInput = sql.trim();
        // Allow a single trailing semicolon
        if (sanitizedInput.endsWith(";")) {
            sanitizedInput = sanitizedInput.substring(0, sanitizedInput.length() - 1).trim();
        }

        // Rule 1: Single statement, clean parse
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(sanitizedInput);
        } catch (Exception e) {
            return logRejection(sql,
                    SqlGuardResult.failure(new SqlViolation("PARSE_ERROR", "SQL parsing failed: " + e.getMessage())));
        }

        if (statements == null || statements.getStatements().isEmpty()) {
            return logRejection(sql,
                    SqlGuardResult.failure(new SqlViolation("EMPTY_SQL", "No executable SQL statements found")));
        }

        if (statements.getStatements().size() > 1) {
            return logRejection(sql, SqlGuardResult.failure(new SqlViolation("MULTIPLE_STATEMENTS",
                    "Multiple statements or stacked queries are strictly forbidden")));
        }

        Statement stmt = statements.getStatements().get(0);
        List<SqlViolation> violations = new ArrayList<>();

        // Rule 2: Statement type
        if (!(stmt instanceof Select select)) {
            return logRejection(sql, SqlGuardResult.failure(new SqlViolation("STATEMENT_TYPE_DISALLOWED",
                    "Only read-only SELECT statements are permitted; got " + stmt.getClass().getSimpleName())));
        }

        // Check for locking clauses (FOR UPDATE / FOR SHARE)
        if (select.getForClause() != null || select.getForMode() != null || select.getForUpdate() != null
                || (select.getForUpdateTables() != null && !select.getForUpdateTables().isEmpty())) {
            violations.add(new SqlViolation("LOCKING_CLAUSE_DISALLOWED",
                    "Locking clauses (FOR UPDATE, FOR SHARE) are strictly forbidden"));
        }

        // Rule 3 & 4: Table allow-list (CTE-aware) & System catalog rejection
        Set<String> declaredCtes = extractCteNames(select);

        TablesNamesFinder tablesNamesFinder = new TablesNamesFinder();
        List<String> rawTableNames = tablesNamesFinder.getTableList((Statement) select);
        Set<String> referencedTables = new LinkedHashSet<>();
        Map<String, String> aliasToTable = new HashMap<>();

        for (String tbl : rawTableNames) {
            String normalizedTbl = tbl.replace("\"", "").replace("`", "").replace("'", "").trim();
            String lowerTbl = normalizedTbl.toLowerCase(Locale.ROOT);

            // Check schema
            String schema = null;
            if (lowerTbl.contains(".")) {
                schema = lowerTbl.substring(0, lowerTbl.indexOf('.'));
            }

            if (schema != null && SYSTEM_SCHEMAS.contains(schema)) {
                violations.add(new SqlViolation("SYSTEM_CATALOG_FORBIDDEN",
                        "Access to system catalog table '" + tbl + "' is forbidden", tbl));
                continue;
            }

            // If it's a declared CTE, allow it
            if (declaredCtes.contains(lowerTbl)) {
                continue;
            }

            // Strip schema if present before checking model
            String pureTableName = lowerTbl.contains(".") ? lowerTbl.substring(lowerTbl.lastIndexOf('.') + 1)
                    : lowerTbl;
            if (!model.isTableAllowed(pureTableName)) {
                violations.add(new SqlViolation("TABLE_NOT_ALLOWED",
                        "Table '" + tbl + "' is not declared in the semantic layer", tbl));
            } else {
                referencedTables.add(pureTableName);
                aliasToTable.put(pureTableName, pureTableName);
            }
        }

        // Rule 3 (Functions) & Rule 4 (Denied Columns) & SELECT INTO
        inspectAstExpressions(select, referencedTables, aliasToTable, violations);

        // Rule 5: Limit enforcement (may add LIMIT_EXCEEDS_CAP violations under REJECT)
        enforceLimit(select, limits, violations);

        if (!violations.isEmpty()) {
            return logRejection(sql, SqlGuardResult.failure(violations));
        }

        return SqlGuardResult.success(select.toString());
    }

    private static SqlGuardResult logRejection(@Nullable String sql, SqlGuardResult result) {
        List<String> codes = result.violations().stream().map(SqlViolation::code).toList();
        log.info("SQL guard rejected query: {} (violations={})", SqlLiteralMasker.mask(sql), codes);
        return result;
    }

    private Set<String> extractCteNames(Select select) {
        Set<String> cteNames = new HashSet<>();
        if (select.getWithItemsList() != null) {
            for (WithItem<?> item : select.getWithItemsList()) {
                if (item.getAlias() != null && item.getAlias().getName() != null) {
                    cteNames.add(item.getAlias().getName().toLowerCase(Locale.ROOT));
                }
            }
        }
        return cteNames;
    }

    private void inspectAstExpressions(Select select, Set<String> referencedTables, Map<String, String> aliasToTable,
            List<SqlViolation> violations) {
        AtomicReference<SelectVisitorAdapter<Void>> selectVisitorRef = new AtomicReference<>();
        ExpressionVisitorAdapter<Void> exprVisitor = new ExpressionVisitorAdapter<>() {
            @Override
            public <S> Void visit(ParenthesedSelect subSelect, S context) {
                // Scalar / IN / EXISTS subqueries must get the full select-level inspection
                // (functions, star projections, SELECT INTO), not just expression-level.
                if (subSelect.getSelect() != null) {
                    subSelect.getSelect().accept(selectVisitorRef.get(), context);
                }
                return null;
            }

            @Override
            public <S> Void visit(Select subSelect, S context) {
                if (subSelect instanceof ParenthesedSelect ps) {
                    return visit(ps, context);
                }
                subSelect.accept(selectVisitorRef.get(), context);
                return null;
            }

            @Override
            public <S> Void visit(Function function, S context) {
                checkFunction(function.getName(), violations);
                return super.visit(function, context);
            }

            @Override
            public <S> Void visit(Column column, S context) {
                String colName = column.getColumnName();
                if (colName != null) {
                    String cleanCol = colName.replace("\"", "").replace("`", "").trim();
                    Table table = column.getTable();
                    if (table != null && table.getName() != null) {
                        String rawTable = table.getName().replace("\"", "").replace("`", "").trim()
                                .toLowerCase(Locale.ROOT);
                        String resolvedTable = aliasToTable.getOrDefault(rawTable, rawTable);
                        if (model.isColumnDenied(resolvedTable, cleanCol)) {
                            violations.add(new SqlViolation("COLUMN_DENIED",
                                    "Column '" + cleanCol + "' in table '" + resolvedTable + "' is denied by policy",
                                    cleanCol));
                        }
                    } else {
                        // Unqualified column reference: check against all referenced tables in this query
                        for (String tbl : referencedTables) {
                            if (model.isColumnDenied(tbl, cleanCol)) {
                                violations.add(new SqlViolation("COLUMN_DENIED",
                                        "Column '" + cleanCol + "' is denied by policy on table '" + tbl + "'",
                                        cleanCol));
                            }
                        }
                    }
                }
                return super.visit(column, context);
            }
        };

        SelectVisitorAdapter<Void> selectVisitor = new SelectVisitorAdapter<>(exprVisitor) {
            @Override
            public <S> Void visit(PlainSelect plainSelect, S context) {
                // Collect table aliases locally for this PlainSelect
                Map<String, String> localAliasToTable = new HashMap<>(aliasToTable);
                collectAliases(plainSelect.getFromItem(), localAliasToTable, violations);
                if (plainSelect.getJoins() != null) {
                    for (Join join : plainSelect.getJoins()) {
                        collectAliases(join.getRightItem(), localAliasToTable, violations);
                    }
                }
                aliasToTable.putAll(localAliasToTable);

                // Check top-level SELECT items for Star projection on tables with denyColumns
                checkStarProjections(plainSelect, localAliasToTable, violations);

                // Check SELECT INTO
                if ((plainSelect.getIntoTables() != null && !plainSelect.getIntoTables().isEmpty())
                        || plainSelect.getMySqlSelectIntoClause() != null || plainSelect.getIntoTempTable() != null) {
                    violations.add(new SqlViolation("SELECT_INTO_DISALLOWED", "SELECT ... INTO is not permitted"));
                }
                return super.visit(plainSelect, context);
            }
        };

        selectVisitorRef.set(selectVisitor);
        select.accept(selectVisitor, null);
    }

    private void checkStarProjections(PlainSelect plainSelect, Map<String, String> localAliasToTable,
            List<SqlViolation> violations) {
        if (plainSelect.getSelectItems() == null) {
            return;
        }

        // Identify allowed base tables referenced locally in this PlainSelect
        Set<String> localBaseTables = new LinkedHashSet<>();
        for (String tbl : localAliasToTable.values()) {
            if (model.isTableAllowed(tbl)) {
                localBaseTables.add(tbl);
            }
        }

        for (SelectItem<?> item : plainSelect.getSelectItems()) {
            Expression expr = item.getExpression();
            if (expr instanceof AllTableColumns atc) {
                Table table = atc.getTable();
                if (table != null && table.getName() != null) {
                    String rawTable = table.getName().replace("\"", "").replace("`", "").trim()
                            .toLowerCase(Locale.ROOT);
                    if (rawTable.contains(".")) {
                        rawTable = rawTable.substring(rawTable.lastIndexOf('.') + 1);
                    }
                    String resolvedTable = localAliasToTable.getOrDefault(rawTable, rawTable);
                    var semTable = model.findTable(resolvedTable);
                    if (semTable.isPresent() && !semTable.get().denyColumns().isEmpty()) {
                        violations.add(new SqlViolation("STAR_SELECT_DENIED", "Star projection '" + atc
                                + "' is forbidden because table '" + resolvedTable + "' defines denied columns",
                                atc.toString()));
                    }
                }
            } else if (expr instanceof AllColumns) {
                // Reject if ANY base table in this PlainSelect's FROM/JOIN defines denyColumns
                for (String tbl : localBaseTables) {
                    var semTable = model.findTable(tbl);
                    if (semTable.isPresent() && !semTable.get().denyColumns().isEmpty()) {
                        violations.add(new SqlViolation("STAR_SELECT_DENIED",
                                "Star projection '*' is forbidden because referenced table '" + tbl
                                        + "' defines denied columns",
                                "*"));
                        break;
                    }
                }
            }
        }
    }

    private void collectAliases(FromItem fromItem, Map<String, String> aliasToTable, List<SqlViolation> violations) {
        if (fromItem == null) {
            return;
        }
        if (fromItem instanceof Table t) {
            String tblName = t.getName().replace("\"", "").replace("`", "").trim().toLowerCase(Locale.ROOT);
            if (tblName.contains(".")) {
                tblName = tblName.substring(tblName.lastIndexOf('.') + 1);
            }
            aliasToTable.put(tblName, tblName);
            if (t.getAlias() != null && t.getAlias().getName() != null) {
                String alias = t.getAlias().getName().replace("\"", "").replace("`", "").trim()
                        .toLowerCase(Locale.ROOT);
                aliasToTable.put(alias, tblName);
            }
        } else if (fromItem instanceof TableFunction tf) {
            if (tf.getFunction() != null) {
                checkFunction(tf.getFunction().getName(), violations);
            }
        }
    }

    private void checkFunction(String name, List<SqlViolation> violations) {
        if (name != null) {
            String lowerName = name.trim().toLowerCase(Locale.ROOT).replace("\"", "").replace("`", "");
            // Schema/package-qualified calls (pg_catalog.lo_import, SYS.DBMS_SYSTEM.SET_EV) must not dodge the list
            String[] parts = lowerName.split("\\.");
            String baseName = parts[parts.length - 1];
            boolean forbidden = denyFunctions.contains(baseName);
            for (String part : parts) {
                if (part.startsWith("dbms_") || part.startsWith("utl_") || part.startsWith("xp_")
                        || denyFunctions.contains(part)) {
                    forbidden = true;
                }
            }
            if (forbidden) {
                violations.add(new SqlViolation("FORBIDDEN_FUNCTION", "Function '" + name + "' is forbidden", name));
            }
        }
    }

    private void enforceLimit(Select select, GuardLimits limits, List<SqlViolation> violations) {
        int effectiveMaxRows = limits.maxRows() > 0 ? limits.maxRows() : 1000;
        Integer defaultLimit = limits.defaultLimit();
        LimitPolicy policy = limits.limitPolicy() != null ? limits.limitPolicy() : LimitPolicy.CLAMP;
        if (select instanceof PlainSelect plainSelect) {
            applyLimitPolicy(policy, plainSelect.getLimit(), plainSelect.getFetch(), effectiveMaxRows, violations);
            if (plainSelect.getLimit() == null && plainSelect.getFetch() == null && defaultLimit != null) {
                Limit newLimit = new Limit();
                newLimit.setRowCount(new LongValue(defaultLimit));
                plainSelect.setLimit(newLimit);
            }
        } else if (select instanceof ParenthesedSelect parenthesedSelect) {
            Limit limit = parenthesedSelect.getLimit();
            Fetch fetch = parenthesedSelect.getFetch();
            if (limit == null && fetch == null) {
                Select inner = parenthesedSelect.getSelect();
                if (inner != null && SqlLimits.hasExplicitLimit(inner)) {
                    enforceLimit(inner, limits, violations);
                    return;
                }
            }
            applyLimitPolicy(policy, limit, fetch, effectiveMaxRows, violations);
            if (parenthesedSelect.getLimit() == null && parenthesedSelect.getFetch() == null && defaultLimit != null) {
                Limit newLimit = new Limit();
                newLimit.setRowCount(new LongValue(defaultLimit));
                parenthesedSelect.setLimit(newLimit);
            }
        } else if (select instanceof SetOperationList setOp) {
            Limit limit = setOp.getLimit();
            Fetch fetch = setOp.getFetch();
            if (limit == null && fetch == null) {
                // JSqlParser represents `A UNION B LIMIT 7` as a LIMIT on B, not on the
                // set operation. Apply the policy to that branch; otherwise a clamp or
                // rejection would be skipped and a default limit would serialize twice.
                Select last = SqlLimits.lastSelect(setOp);
                if (last != null && SqlLimits.hasTrailingLimit(last)) {
                    enforceLimit(last, limits, violations);
                    return;
                }
                if (last != null && SqlLimits.hasExplicitLimit(last)) {
                    // A parenthesized branch may carry its own local LIMIT. Enforce that
                    // limit, but the set operation still needs a top-level bound.
                    enforceLimit(last, limits, violations);
                }
            }
            applyLimitPolicy(policy, limit, fetch, effectiveMaxRows, violations);
            if (setOp.getLimit() == null && setOp.getFetch() == null && defaultLimit != null) {
                Limit newLimit = new Limit();
                newLimit.setRowCount(new LongValue(defaultLimit));
                setOp.setLimit(newLimit);
            }
        }
    }

    private void applyLimitPolicy(LimitPolicy policy, @Nullable Limit limit, @Nullable Fetch fetch,
            int effectiveMaxRows, List<SqlViolation> violations) {
        if (policy == LimitPolicy.REJECT) {
            if (limit != null) {
                if (limit.isLimitAll()) {
                    violations.add(new SqlViolation("LIMIT_EXCEEDS_CAP",
                            "LIMIT ALL exceeds the maximum permitted row limit of " + effectiveMaxRows, "LIMIT ALL"));
                } else if (limit.getRowCount() instanceof LongValue lv) {
                    if (lv.getValue() > effectiveMaxRows) {
                        violations.add(limitExceeded(lv.getValue(), effectiveMaxRows));
                    }
                } else if (limit.getRowCount() != null) {
                    violations.add(limitExceeded(limit.getRowCount().toString(), effectiveMaxRows));
                }
            } else if (fetch != null) {
                if (fetch.getExpression() instanceof LongValue lv) {
                    if (lv.getValue() > effectiveMaxRows) {
                        violations.add(limitExceeded(lv.getValue(), effectiveMaxRows));
                    }
                } else if (fetch.getExpression() != null) {
                    violations.add(limitExceeded(fetch.getExpression().toString(), effectiveMaxRows));
                }
            }
            return;
        }

        if (limit != null) {
            if (limit.isLimitAll()) {
                limit.setLimitAll(false);
                limit.setRowCount(new LongValue(effectiveMaxRows));
            } else if (limit.getRowCount() instanceof LongValue lv) {
                if (lv.getValue() > effectiveMaxRows) {
                    lv.setValue(effectiveMaxRows);
                }
            }
        } else if (fetch != null) {
            if (fetch.getExpression() instanceof LongValue lv) {
                if (lv.getValue() > effectiveMaxRows) {
                    lv.setValue(effectiveMaxRows);
                }
            }
        }
    }

    private static SqlViolation limitExceeded(Object limit, int maxRows) {
        return new SqlViolation("LIMIT_EXCEEDS_CAP",
                "Explicit LIMIT " + limit + " exceeds the maximum permitted row limit of " + maxRows,
                String.valueOf(limit));
    }
}
