package io.github.nabehhq.nabeh.core.guard;

import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import net.sf.jsqlparser.expression.DateValue;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.HexValue;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TimeValue;
import net.sf.jsqlparser.expression.TimestampValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.util.deparser.ExpressionDeParser;
import net.sf.jsqlparser.util.deparser.SelectDeParser;
import net.sf.jsqlparser.util.deparser.StatementDeParser;

/**
 * Produces a log-safe form of SQL text by parsing it and writing every literal as {@code ?}. Identifiers are kept as
 * written. When the SQL cannot be parsed, control characters are flattened, quoted literals are masked and the result
 * is capped at {@link #MAX_LENGTH}.
 */
public final class SqlLiteralMasker {

    private static final int MAX_LENGTH = 2048;
    private static final String TRUNCATION_MARKER = "…[truncated]";
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}\\u2028\\u2029]");
    private static final Pattern QUOTED_LITERAL = Pattern.compile("'(?:''|[^'])*'");

    private SqlLiteralMasker() {
    }

    public static @Nullable String mask(@Nullable String sql) {
        if (sql == null || sql.isBlank()) {
            return logSafe(sql);
        }
        try {
            Statements statements = CCJSqlParserUtil.parseStatements(sql.trim());
            if (statements == null || statements.getStatements().isEmpty()) {
                return logSafe(sql);
            }
            StringBuilder out = new StringBuilder();
            for (Statement statement : statements.getStatements()) {
                if (!out.isEmpty()) {
                    out.append("; ");
                }
                out.append(deparseMasked(statement));
            }
            return logSafe(out.toString());
        } catch (Exception | StackOverflowError e) {
            return logSafe(sql);
        }
    }

    private static String deparseMasked(Statement statement) {
        StringBuilder buffer = new StringBuilder();
        MaskingExpressionDeParser expressionDeParser = new MaskingExpressionDeParser(buffer);
        SelectDeParser selectDeParser = new SelectDeParser(expressionDeParser, buffer);
        expressionDeParser.setSelectVisitor(selectDeParser);
        StatementDeParser statementDeParser = new StatementDeParser(expressionDeParser, selectDeParser, buffer);
        statement.accept(statementDeParser);
        return buffer.toString();
    }

    private static @Nullable String logSafe(@Nullable String text) {
        if (text == null) {
            return null;
        }
        String flat = CONTROL_CHARS.matcher(text).replaceAll(" ");
        String masked = QUOTED_LITERAL.matcher(flat).replaceAll("?");
        return truncate(masked, MAX_LENGTH);
    }

    private static String truncate(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength - TRUNCATION_MARKER.length()) + TRUNCATION_MARKER;
    }

    private static final class MaskingExpressionDeParser extends ExpressionDeParser {

        private MaskingExpressionDeParser(StringBuilder buffer) {
            super(null, buffer);
        }

        @Override
        public <S> StringBuilder visit(StringValue value, S context) {
            return getBuilder().append('?');
        }

        @Override
        public void visit(StringValue value) {
            getBuilder().append('?');
        }

        @Override
        public <S> StringBuilder visit(LongValue value, S context) {
            return getBuilder().append('?');
        }

        @Override
        public void visit(LongValue value) {
            getBuilder().append('?');
        }

        @Override
        public <S> StringBuilder visit(DoubleValue value, S context) {
            return getBuilder().append('?');
        }

        @Override
        public void visit(DoubleValue value) {
            getBuilder().append('?');
        }

        @Override
        public <S> StringBuilder visit(HexValue value, S context) {
            return getBuilder().append('?');
        }

        @Override
        public void visit(HexValue value) {
            getBuilder().append('?');
        }

        @Override
        public <S> StringBuilder visit(DateValue value, S context) {
            return getBuilder().append('?');
        }

        @Override
        public void visit(DateValue value) {
            getBuilder().append('?');
        }

        @Override
        public <S> StringBuilder visit(TimeValue value, S context) {
            return getBuilder().append('?');
        }

        @Override
        public void visit(TimeValue value) {
            getBuilder().append('?');
        }

        @Override
        public <S> StringBuilder visit(TimestampValue value, S context) {
            return getBuilder().append('?');
        }

        @Override
        public void visit(TimestampValue value) {
            getBuilder().append('?');
        }
    }
}
