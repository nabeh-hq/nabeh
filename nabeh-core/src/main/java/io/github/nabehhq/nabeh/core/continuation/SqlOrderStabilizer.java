package io.github.nabehhq.nabeh.core.continuation;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import io.github.nabehhq.nabeh.core.semantic.SemanticColumn;
import io.github.nabehhq.nabeh.core.semantic.SemanticModel;
import io.github.nabehhq.nabeh.core.semantic.SemanticTable;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.WithItem;

/**
 * Appends a deterministic primary-key tie-breaker to {@code ORDER BY} on eligible single-table {@link PlainSelect}
 * insight queries so repeated pages never duplicate or skip rows.
 */
public final class SqlOrderStabilizer {

    private static final Pattern SAFE_UNQUOTED = Pattern.compile("^[a-z_][a-z0-9_]*$");
    private static final Set<String> RESERVED_KEYWORDS = Set.of("select", "from", "where", "order", "group", "by",
            "limit", "offset", "fetch", "union", "user", "key", "index", "table", "column", "date", "time", "year",
            "month", "day", "value", "values", "type", "check", "default", "primary", "foreign", "constraint");

    private static final Set<String> AGGREGATE_FUNCTIONS = Set.of("count", "sum", "avg", "min", "max", "stddev",
            "stddev_pop", "stddev_samp", "variance", "var_pop", "var_samp", "group_concat", "string_agg", "array_agg",
            "json_agg", "json_arrayagg", "any_value", "bit_and", "bit_or", "bit_xor", "median", "percentile_cont",
            "percentile_disc", "collect_list", "listagg");

    public record StabilizationResult(String sql, boolean stabilized, boolean orderDeterministic) {
    }

    private SqlOrderStabilizer() {
    }

    public static StabilizationResult stabilize(String sql, SemanticModel model) {
        Objects.requireNonNull(sql, "sql must not be null");
        Objects.requireNonNull(model, "model must not be null");

        Select select = parseSelect(sql);
        if (!(select instanceof PlainSelect plainSelect)) {
            boolean hasOrder = select != null && select.getOrderByElements() != null
                    && !select.getOrderByElements().isEmpty();
            return new StabilizationResult(sql, false, hasOrder);
        }

        boolean hasOrder = plainSelect.getOrderByElements() != null && !plainSelect.getOrderByElements().isEmpty();

        // Restrict automatic PK tie-breaker injection strictly to single-base-table PlainSelects
        if ((plainSelect.getJoins() != null && !plainSelect.getJoins().isEmpty()) || plainSelect.getDistinct() != null
                || plainSelect.getGroupBy() != null || plainSelect.getHaving() != null
                || hasAggregateOrWindow(plainSelect)) {
            return new StabilizationResult(sql, false, hasOrder);
        }

        if (!(plainSelect.getFromItem() instanceof Table fromTable)) {
            return new StabilizationResult(sql, false, hasOrder);
        }

        String rawTable = stripQuotes(fromTable.getName());
        String pureTable = rawTable.contains(".") ? rawTable.substring(rawTable.lastIndexOf('.') + 1) : rawTable;
        Set<String> declaredCtes = extractCteNames(plainSelect);
        if (declaredCtes.contains(pureTable.toLowerCase(Locale.ROOT))) {
            return new StabilizationResult(sql, false, hasOrder);
        }

        var semTableOpt = model.findTable(pureTable);
        if (semTableOpt.isEmpty()) {
            return new StabilizationResult(sql, false, hasOrder);
        }
        SemanticTable semTable = semTableOpt.get();
        List<SemanticColumn> pks = semTable.primaryKeys().stream().filter(pk -> !semTable.isColumnDenied(pk.name()))
                .toList();
        if (pks.isEmpty()) {
            return new StabilizationResult(sql, false, hasOrder);
        }

        Set<String> existingOrderCols = orderedColumnNames(plainSelect.getOrderByElements());
        List<SemanticColumn> missingPks = pks.stream()
                .filter(pk -> !existingOrderCols.contains(pk.name().toLowerCase(Locale.ROOT))).toList();
        if (missingPks.isEmpty()) {
            return new StabilizationResult(sql, false, true);
        }

        Table qualifier = buildQualifier(fromTable);
        String dialect = model.dialect();
        for (SemanticColumn pk : missingPks) {
            OrderByElement element = new OrderByElement();
            element.setExpression(new Column(qualifier, formatIdentifier(pk.name(), dialect)));
            element.setAsc(true);
            element.setAscDescPresent(true);
            plainSelect.addOrderByElements(element);
        }
        return new StabilizationResult(plainSelect.toString(), true, true);
    }

    private static boolean hasAggregateOrWindow(PlainSelect plainSelect) {
        if (plainSelect.getSelectItems() == null) {
            return false;
        }
        AtomicBoolean detected = new AtomicBoolean(false);
        ExpressionVisitorAdapter<Void> visitor = new ExpressionVisitorAdapter<>() {
            @Override
            public <S> Void visit(AnalyticExpression aexpr, S context) {
                detected.set(true);
                return null;
            }

            @Override
            public <S> Void visit(Function function, S context) {
                String name = function.getName() == null ? "" : function.getName().trim().toLowerCase(Locale.ROOT);
                if (AGGREGATE_FUNCTIONS.contains(name)) {
                    detected.set(true);
                }
                return super.visit(function, context);
            }
        };
        for (SelectItem<?> item : plainSelect.getSelectItems()) {
            Expression expr = item.getExpression();
            if (expr != null) {
                expr.accept(visitor, null);
                if (detected.get()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> orderedColumnNames(List<OrderByElement> elements) {
        if (elements == null || elements.isEmpty()) {
            return Set.of();
        }
        Set<String> cols = new HashSet<>();
        for (OrderByElement el : elements) {
            if (el.getExpression() instanceof Column col && col.getColumnName() != null) {
                cols.add(stripQuotes(col.getColumnName()).toLowerCase(Locale.ROOT));
            }
        }
        return cols;
    }

    private static Table buildQualifier(Table fromTable) {
        if (fromTable.getAlias() != null && fromTable.getAlias().getName() != null
                && !fromTable.getAlias().getName().isBlank()) {
            return new Table(fromTable.getAlias().getName());
        }
        String raw = fromTable.getName();
        String pure = raw.contains(".") ? raw.substring(raw.lastIndexOf('.') + 1) : raw;
        return new Table(pure);
    }

    private static String formatIdentifier(String ident, String dialect) {
        String trimmed = ident.trim();
        if (SAFE_UNQUOTED.matcher(trimmed).matches() && !RESERVED_KEYWORDS.contains(trimmed)) {
            return trimmed;
        }
        boolean mysqlStyle = dialect != null && (dialect.toLowerCase(Locale.ROOT).contains("mysql")
                || dialect.toLowerCase(Locale.ROOT).contains("mariadb"));
        String quote = mysqlStyle ? "`" : "\"";
        return quote + trimmed.replace(quote, quote + quote) + quote;
    }

    private static String stripQuotes(String raw) {
        return raw.replace("\"", "").replace("`", "").trim();
    }

    private static Set<String> extractCteNames(Select select) {
        Set<String> cteNames = new HashSet<>();
        if (select.getWithItemsList() != null) {
            for (WithItem<?> item : select.getWithItemsList()) {
                if (item.getAlias() != null && item.getAlias().getName() != null) {
                    cteNames.add(stripQuotes(item.getAlias().getName()).toLowerCase(Locale.ROOT));
                }
            }
        }
        return cteNames;
    }

    private static Select parseSelect(String sql) {
        if (sql == null || sql.isBlank()) {
            return null;
        }
        String input = sql.trim();
        if (input.endsWith(";")) {
            input = input.substring(0, input.length() - 1).trim();
        }
        try {
            Statement stmt = CCJSqlParserUtil.parse(input);
            return stmt instanceof Select select ? select : null;
        } catch (Exception e) {
            return null;
        }
    }
}
