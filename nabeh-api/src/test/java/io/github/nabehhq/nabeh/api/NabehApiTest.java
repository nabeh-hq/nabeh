package io.github.nabehhq.nabeh.api;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NabehApiTest {

    @Test
    void askRequestValidation() {
        AskRequest req = new AskRequest("What are the total sales?");
        assertThat(req.question()).isEqualTo("What are the total sales?");
        assertThat(req.timezone()).isNull();

        assertThatThrownBy(() -> new AskRequest("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void stageEventFactoryMethods() {
        StageEvent started = StageEvent.started(Stage.GENERATE, "Generating SQL");
        assertThat(started.stage()).isEqualTo(Stage.GENERATE);
        assertThat(started.type()).isEqualTo(StageEventType.STARTED);
        assertThat(started.message()).isEqualTo("Generating SQL");
        assertThat(started.timestamp()).isNotNull();

        StageEvent completed = StageEvent.completed(Stage.GENERATE, "SQL generated", "SELECT 1");
        assertThat(completed.type()).isEqualTo(StageEventType.COMPLETED);
        assertThat(completed.payload()).isEqualTo("SELECT 1");
    }

    @Test
    void queryResultImmutability() {
        List<ColumnMeta> columns = List.of(new ColumnMeta("total", "DECIMAL", 10, false));
        List<Map<String, Object>> rows = List.of(Map.of("total", 100));
        Map<Stage, Long> timings = Map.of(Stage.GENERATE, 120L);
        List<String> warnings = List.of("Default limit applied");

        QueryResult result = new QueryResult("SELECT 1", "Calculates sales", "Total sales is 100", "en", columns, rows,
                1, timings, warnings);

        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(result.columns()).hasSize(1);
        assertThatThrownBy(() -> result.columns().add(new ColumnMeta("x", "INT", 4, true)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new QueryResult(null, null, null, null, columns, rows, 1, timings, warnings))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void exceptionsCarryMetadata() {
        SqlViolation violation = new SqlViolation("TABLE_NOT_FOUND", "Table users not allowed", "users");
        GuardRejectedException guardEx = new GuardRejectedException("Blocked", "SELECT * FROM users",
                List.of(violation));
        assertThat(guardEx.getErrorCode()).isEqualTo("GUARD_REJECTED");
        assertThat(guardEx.getSql()).isEqualTo("SELECT * FROM users");
        assertThat(guardEx.getViolations()).containsExactly(violation);

        InvalidSqlException invalidSql = new InvalidSqlException("Bad syntax", "SELCT 1");
        assertThat(invalidSql.getErrorCode()).isEqualTo("INVALID_SQL");
        assertThat(invalidSql.getSql()).isEqualTo("SELCT 1");

        TooManyConcurrentQueriesException concurrencyEx = new TooManyConcurrentQueriesException("Too busy", 10);
        assertThat(concurrencyEx.getMaxConcurrent()).isEqualTo(10);

        UnauthenticatedException unauthEx = new UnauthenticatedException("Login required");
        assertThat(unauthEx.getErrorCode()).isEqualTo("UNAUTHENTICATED");

        QuestionRejectedException qEx = new QuestionRejectedException("Too long");
        assertThat(qEx.getErrorCode()).isEqualTo("QUESTION_REJECTED");

        QuestionRejectedException mutative = new QuestionRejectedException(
                QuestionRejectedException.MUTATIVE_INTENT_MESSAGE, QuestionRejectedException.MUTATIVE_INTENT);
        assertThat(mutative.getErrorCode()).isEqualTo(QuestionRejectedException.MUTATIVE_INTENT);
        assertThat(mutative.getLength()).isEqualTo(-1);
    }

    @Test
    void callerScopeAndCallerKeys() {
        CallerScope scope1 = new CallerScope("alice");
        assertThat(scope1.actorId()).isEqualTo("alice");
        assertThat(scope1.tenantId()).isNull();
        assertThat(scope1.partitionKey()).isEqualTo("alice");
        assertThat(CallerKeys.conversation(scope1, "conv-1")).isEqualTo("alice:conv-1");

        CallerScope scope2 = new CallerScope("bob", "tenant-42");
        assertThat(scope2.partitionKey()).isEqualTo("tenant-42:bob");
        assertThat(CallerKeys.conversation(scope2, "conv:attack:1")).isEqualTo("tenant-42:bob:conv_attack_1");

        assertThat(CallerScope.HOST.partitionKey()).isEqualTo("host");
        assertThat(CallerScope.ANONYMOUS.partitionKey()).isEqualTo("anonymous");

        assertThatThrownBy(() -> new CallerScope("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void queryCancellationNoop() {
        QueryCancellation noop = QueryCancellation.noop();
        assertThat(noop.isCancelled()).isFalse();
        noop.cancel();
        assertThat(noop.isCancelled()).isFalse();
    }
}
