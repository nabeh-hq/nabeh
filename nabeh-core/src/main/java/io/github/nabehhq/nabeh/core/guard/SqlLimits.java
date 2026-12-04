package io.github.nabehhq.nabeh.core.guard;

import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.Fetch;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.Offset;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;

/**
 * Small AST helpers for the caller-authored SQL size and pagination contract.
 * <p>
 * The guard has already validated the statement, so these helpers only inspect and rewrite the top-level
 * {@code LIMIT}/{@code FETCH}/{@code OFFSET}/{@code TOP} of a sanitized SELECT.
 */
public final class SqlLimits {

    /**
     * Conservative cue that the user asked for a bounded result. Used to distinguish caller-requested top-N limits from
     * server-injected default preview limits.
     */
    private static final Pattern EXPLICIT_ROW_LIMIT = Pattern
            .compile("(?i)(?:\\b(?:top|first|latest|last|only|limit|max(?:imum)?)\\s+\\d+\\b)"
                    + "|(?:\\b(?:up\\s+to|at\\s+most|no\\s+more\\s+than)\\s+\\d+\\b)"
                    + "|(?:\\b\\d+\\s+(?:rows?|records?|results?|customers?|orders?|items?|entries|shipments?)\\b)"
                    + "|(?:(?:أعلى|أول|أفضل|آخر|حد)\\s+\\d+)");

    private static final Set<String> AGGREGATE_FUNCTIONS = Set.of("count", "sum", "avg", "min", "max", "stddev",
            "stddev_pop", "stddev_samp", "variance", "var_pop", "var_samp", "group_concat", "string_agg", "array_agg",
            "json_agg", "json_arrayagg", "any_value", "bit_and", "bit_or", "bit_xor", "median", "percentile_cont",
            "percentile_disc", "collect_list", "listagg");

    private SqlLimits() {
    }

    /**
     * Returns true when the natural-language question appears to specify an explicit numeric row limit (e.g., "top
     * 10").
     */
    public static boolean hasExplicitRowLimit(@Nullable String question) {
        return question != null && EXPLICIT_ROW_LIMIT.matcher(question).find();
    }

    /**
     * Returns the explicit finite top-level row limit of the sanitized SQL.
     * <p>
     * {@link OptionalLong#empty()} means "no provably bounded limit": no {@code LIMIT}/{@code FETCH},
     * {@code LIMIT ALL}, or a non-literal expression. Parsing failures also return empty; the caller has already
     * validated the SQL.
     */
    public static OptionalLong explicitTopLevelLimit(String sql) {
        Select select = parseSelect(sql);
        if (select == null) {
            return OptionalLong.empty();
        }
        return explicitTopLevelLimit(select);
    }

    /**
     * Returns the explicit finite top-level {@code OFFSET} of the sanitized SQL, or empty when none is present.
     */
    public static OptionalLong explicitTopLevelOffset(String sql) {
        Select select = parseSelect(sql);
        if (select == null) {
            return OptionalLong.empty();
        }
        return explicitTopLevelOffset(select);
    }

    private static OptionalLong explicitTopLevelLimit(Select select) {
        Limit limit;
        Fetch fetch;
        if (select instanceof PlainSelect plainSelect) {
            limit = plainSelect.getLimit();
            fetch = plainSelect.getFetch();
        } else if (select instanceof ParenthesedSelect parenthesedSelect) {
            limit = parenthesedSelect.getLimit();
            fetch = parenthesedSelect.getFetch();
            if (limit == null && fetch == null && parenthesedSelect.getSelect() != null) {
                return explicitTopLevelLimit(parenthesedSelect.getSelect());
            }
        } else if (select instanceof SetOperationList setOperationList) {
            limit = setOperationList.getLimit();
            fetch = setOperationList.getFetch();
            if (limit == null && fetch == null) {
                // JSqlParser attaches a trailing LIMIT/FETCH to the last branch of a
                // set operation (`A UNION B LIMIT 7`), even though it applies to the
                // whole result. A limit inside a parenthesized branch is local, not
                // top-level, so only follow the plain/set-operation representation.
                Select last = lastSelect(setOperationList);
                return last != null && hasTrailingLimit(last) ? explicitTopLevelLimit(last) : OptionalLong.empty();
            }
        } else {
            return OptionalLong.empty();
        }
        return readLimit(limit, fetch);
    }

    private static OptionalLong explicitTopLevelOffset(Select select) {
        Limit limit;
        Offset offset;
        if (select instanceof PlainSelect plainSelect) {
            limit = plainSelect.getLimit();
            offset = plainSelect.getOffset();
        } else if (select instanceof ParenthesedSelect parenthesedSelect) {
            limit = parenthesedSelect.getLimit();
            offset = parenthesedSelect.getOffset();
            if (limit == null && offset == null && parenthesedSelect.getSelect() != null) {
                return explicitTopLevelOffset(parenthesedSelect.getSelect());
            }
        } else if (select instanceof SetOperationList setOperationList) {
            limit = setOperationList.getLimit();
            offset = setOperationList.getOffset();
            if (limit == null && offset == null) {
                Select last = lastSelect(setOperationList);
                return last != null && hasTrailingPagination(last) ? explicitTopLevelOffset(last)
                        : OptionalLong.empty();
            }
        } else {
            return OptionalLong.empty();
        }
        if (offset != null && offset.getOffset() instanceof LongValue lv) {
            return OptionalLong.of(lv.getValue());
        }
        if (limit != null && limit.getOffset() instanceof LongValue lv) {
            return OptionalLong.of(lv.getValue());
        }
        return OptionalLong.empty();
    }

    private static OptionalLong readLimit(@Nullable Limit limit, @Nullable Fetch fetch) {
        if (limit != null) {
            if (limit.isLimitAll()) {
                return OptionalLong.empty();
            }
            if (limit.getRowCount() instanceof LongValue longValue) {
                return OptionalLong.of(longValue.getValue());
            }
            return OptionalLong.empty();
        }
        if (fetch != null && fetch.getExpression() instanceof LongValue longValue) {
            return OptionalLong.of(longValue.getValue());
        }
        return OptionalLong.empty();
    }

    /**
     * Returns the sanitized SQL with a server-side {@code LIMIT probeLimit} applied.
     * <p>
     * Only called for a query without a finite explicit limit. The limit is set on the parsed AST rather than
     * string-concatenated so a trailing clause or an existing {@code LIMIT ALL} cannot produce invalid SQL.
     */
    public static String withProbeLimit(String sql, long probeLimit) {
        Select select = parseSelect(sql);
        if (select == null) {
            return sql;
        }
        Limit probe = new Limit();
        probe.setRowCount(new LongValue(probeLimit));
        if (!applyProbeLimit(select, probe)) {
            return sql;
        }
        return select.toString();
    }

    /**
     * Returns the SQL with its top-level {@code LIMIT}/{@code FETCH}/{@code OFFSET}/{@code TOP} removed, or
     * {@code null} when it cannot be parsed. Used to count the full result of a truncated query and extract base SQL
     * for pagination/reports without leaving dangling {@code OFFSET} clauses.
     */
    public static @Nullable String withoutTopLevelLimit(String sql) {
        return withoutTopLevelPagination(sql);
    }

    /**
     * Strips top-level {@code LIMIT}, {@code FETCH}, {@code OFFSET}, and {@code TOP} across {@link PlainSelect},
     * {@link ParenthesedSelect}, and {@link SetOperationList}, leaving nested subqueries and parenthesized UNION
     * branches intact.
     */
    public static @Nullable String withoutTopLevelPagination(String sql) {
        Select select = parseSelect(sql);
        if (select == null) {
            return null;
        }
        stripPagination(select);
        return select.toString();
    }

    /**
     * Rewrites the sanitized SQL AST with an explicit top-level {@code LIMIT} and optional {@code OFFSET}, stripping
     * any prior top-level pagination clauses cleanly across {@link PlainSelect}, {@link ParenthesedSelect}, and
     * {@link SetOperationList}. Returns {@code null} when the SQL cannot be parsed.
     */
    public static @Nullable String withPagination(String sql, long limit, long offset) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive: " + limit);
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative: " + offset);
        }
        Select select = parseSelect(sql);
        if (select == null) {
            return null;
        }
        stripPagination(select);
        Limit newLimit = new Limit();
        newLimit.setRowCount(new LongValue(limit));
        Offset newOffset = null;
        if (offset > 0) {
            newOffset = new Offset();
            newOffset.setOffset(new LongValue(offset));
        }
        select.setLimit(newLimit);
        select.setOffset(newOffset);
        select.setFetch(null);
        return select.toString();
    }

    /**
     * Returns {@code true} when the query is a single-row ungrouped aggregate (for example {@code SELECT COUNT(*)}),
     * proving at most one row can be returned.
     */
    public static boolean isScalarAggregate(String sql) {
        Select select = parseSelect(sql);
        if (!(select instanceof PlainSelect plainSelect)) {
            return false;
        }
        if (plainSelect.getGroupBy() != null || plainSelect.getHaving() != null) {
            return false;
        }
        var items = plainSelect.getSelectItems();
        if (items == null || items.isEmpty()) {
            return false;
        }
        boolean foundAggregate = false;
        for (SelectItem<?> item : items) {
            var expr = item.getExpression();
            if (expr instanceof AllColumns || expr instanceof AllTableColumns) {
                return false;
            }
            AtomicBoolean itemHasAgg = new AtomicBoolean(false);
            AtomicBoolean itemHasBareColumn = new AtomicBoolean(false);
            if (expr != null) {
                expr.accept(new ExpressionVisitorAdapter<Void>() {
                    private int aggregateDepth = 0;

                    @Override
                    public <S> Void visit(Function function, S context) {
                        String name = function.getName() == null ? ""
                                : function.getName().trim().toLowerCase(Locale.ROOT);
                        boolean isAgg = AGGREGATE_FUNCTIONS.contains(name);
                        if (isAgg) {
                            itemHasAgg.set(true);
                            aggregateDepth++;
                        }
                        super.visit(function, context);
                        if (isAgg) {
                            aggregateDepth--;
                        }
                        return null;
                    }

                    @Override
                    public <S> Void visit(Column column, S context) {
                        if (aggregateDepth == 0) {
                            itemHasBareColumn.set(true);
                        }
                        return super.visit(column, context);
                    }
                }, null);
            }
            if (itemHasBareColumn.get()) {
                return false;
            }
            if (itemHasAgg.get()) {
                foundAggregate = true;
            }
        }
        return foundAggregate;
    }

    private static void stripPagination(Select select) {
        if (select instanceof PlainSelect plainSelect) {
            plainSelect.setLimit(null);
            plainSelect.setFetch(null);
            plainSelect.setOffset(null);
            plainSelect.setTop(null);
        } else if (select instanceof ParenthesedSelect parenthesedSelect) {
            boolean hadOuter = parenthesedSelect.getLimit() != null || parenthesedSelect.getFetch() != null
                    || parenthesedSelect.getOffset() != null;
            parenthesedSelect.setLimit(null);
            parenthesedSelect.setFetch(null);
            parenthesedSelect.setOffset(null);
            if (!hadOuter && parenthesedSelect.getSelect() != null) {
                stripPagination(parenthesedSelect.getSelect());
            }
        } else if (select instanceof SetOperationList setOperationList) {
            boolean hadOuter = setOperationList.getLimit() != null || setOperationList.getFetch() != null
                    || setOperationList.getOffset() != null;
            setOperationList.setLimit(null);
            setOperationList.setFetch(null);
            setOperationList.setOffset(null);
            if (!hadOuter) {
                Select last = lastSelect(setOperationList);
                if (last != null && hasTrailingPagination(last)) {
                    stripPagination(last);
                }
            }
        }
    }

    private static boolean applyProbeLimit(Select select, Limit probe) {
        if (select instanceof PlainSelect plainSelect) {
            plainSelect.setLimit(probe);
            plainSelect.setFetch(null);
            return true;
        }
        if (select instanceof ParenthesedSelect parenthesedSelect) {
            if (parenthesedSelect.getLimit() != null || parenthesedSelect.getFetch() != null) {
                parenthesedSelect.setLimit(probe);
                parenthesedSelect.setFetch(null);
                return true;
            }
            Select inner = parenthesedSelect.getSelect();
            if (inner != null && hasExplicitLimit(inner)) {
                return applyProbeLimit(inner, probe);
            }
            parenthesedSelect.setLimit(probe);
            parenthesedSelect.setFetch(null);
            return true;
        }
        if (select instanceof SetOperationList setOperationList) {
            if (setOperationList.getLimit() != null || setOperationList.getFetch() != null) {
                setOperationList.setLimit(probe);
                setOperationList.setFetch(null);
                return true;
            }
            Select last = lastSelect(setOperationList);
            if (last != null && hasTrailingLimit(last)) {
                // `A UNION B LIMIT 7` is represented as a LIMIT on B. Replace that
                // node; setting the set-operation limit too would emit `LIMIT 7 LIMIT n`.
                return applyProbeLimit(last, probe);
            }
            setOperationList.setLimit(probe);
            setOperationList.setFetch(null);
            return true;
        }
        return false;
    }

    static boolean hasTrailingLimit(Select select) {
        if (select instanceof PlainSelect plainSelect) {
            return plainSelect.getLimit() != null || plainSelect.getFetch() != null;
        }
        if (select instanceof SetOperationList setOperationList) {
            if (setOperationList.getLimit() != null || setOperationList.getFetch() != null) {
                return true;
            }
            Select last = lastSelect(setOperationList);
            return last != null && hasTrailingLimit(last);
        }
        return false;
    }

    static boolean hasTrailingPagination(Select select) {
        if (select instanceof PlainSelect plainSelect) {
            return plainSelect.getLimit() != null || plainSelect.getFetch() != null || plainSelect.getOffset() != null
                    || plainSelect.getTop() != null;
        }
        if (select instanceof SetOperationList setOperationList) {
            if (setOperationList.getLimit() != null || setOperationList.getFetch() != null
                    || setOperationList.getOffset() != null) {
                return true;
            }
            Select last = lastSelect(setOperationList);
            return last != null && hasTrailingPagination(last);
        }
        return false;
    }

    static boolean hasExplicitLimit(Select select) {
        if (select instanceof PlainSelect plainSelect) {
            return plainSelect.getLimit() != null || plainSelect.getFetch() != null;
        }
        if (select instanceof ParenthesedSelect parenthesedSelect) {
            if (parenthesedSelect.getLimit() != null || parenthesedSelect.getFetch() != null) {
                return true;
            }
            return parenthesedSelect.getSelect() != null && hasExplicitLimit(parenthesedSelect.getSelect());
        }
        if (select instanceof SetOperationList setOperationList) {
            if (setOperationList.getLimit() != null || setOperationList.getFetch() != null) {
                return true;
            }
            Select last = lastSelect(setOperationList);
            return last != null && hasExplicitLimit(last);
        }
        return false;
    }

    static @Nullable Select lastSelect(SetOperationList setOperationList) {
        var selectList = setOperationList.getSelects();
        if (selectList == null || selectList.isEmpty()) {
            return null;
        }
        return selectList.get(selectList.size() - 1);
    }

    private static @Nullable Select parseSelect(String sql) {
        if (sql == null || sql.isBlank()) {
            return null;
        }
        String input = sql.trim();
        if (input.endsWith(";")) {
            input = input.substring(0, input.length() - 1).trim();
        }
        try {
            Statement statement = CCJSqlParserUtil.parse(input);
            return statement instanceof Select select ? select : null;
        } catch (Exception e) {
            return null;
        }
    }
}
