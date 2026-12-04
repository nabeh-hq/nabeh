package io.github.nabehhq.nabeh.savedquery.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.nabehhq.nabeh.api.ReportFormat;
import io.github.nabehhq.nabeh.api.ReportStatus;
import io.github.nabehhq.nabeh.api.SavedQuery;
import io.github.nabehhq.nabeh.savedquery.support.SavedQueryFixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcSavedQueryRepositoryTest {

    private static final Instant BASE = Instant.parse("2026-10-25T12:00:00Z");

    private JdbcSavedQueryRepository repository;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:saved-queries-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        repository = new JdbcSavedQueryRepository(dataSource);
        createSavedQueriesTable(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void saveAndFindInTenantRoundTripsAllFieldsIncludingSubSecondTimestamps() {
        Instant at = BASE.plusNanos(123_000_000);
        repository.save(SavedQueryFixtures.record("sq-1", "tenant-1", "alice", at));

        SavedQuery found = repository.findInTenant("tenant-1", "sq-1").orElseThrow().query();
        assertThat(found.savedQueryId()).isEqualTo("sq-1");
        assertThat(found.tenantId()).isEqualTo("tenant-1");
        assertThat(found.actorId()).isEqualTo("alice");
        assertThat(found.name()).isEqualTo("query sq-1");
        assertThat(found.sql()).isEqualTo("SELECT * FROM fixture WHERE id = 'sq-1'");
        assertThat(found.format().id()).isEqualTo("csv");
        assertThat(found.createdAt()).isEqualTo(at);
        assertThat(found.updatedAt()).isEqualTo(at);
        assertThat(found.lastUsedAt()).isEqualTo(at);
        assertThat(found.lastRunStatus()).isNull();
        assertThat(found.sqlRedacted()).isFalse();

        assertThat(repository.findInTenant("tenant-2", "sq-1")).isEmpty();

        // A null tenant is normalized to "" at the repository boundary.
        repository.save(SavedQueryFixtures.record("sq-2", null, "alice", BASE));
        assertThat(repository.findInTenant(null, "sq-2")).isPresent();
        assertThat(repository.findInTenant("", "sq-2")).isPresent();
    }

    @Test
    void duplicateSqlIsRejectedPerCreatorByTheUniqueIndex() {
        String twoSpaces = "SELECT id FROM customers WHERE region = 'a  b'";
        String oneSpace = "SELECT id FROM customers WHERE region = 'a b'";
        repository.save(SavedQueryFixtures.withSql("sq-1", "t", "alice", twoSpaces, BASE));
        repository.save(SavedQueryFixtures.withSql("sq-2", "t", "alice", oneSpace, BASE));

        assertThat(repository.findByHash("t", "alice", SavedQueryFixtures.sha256Hex(twoSpaces))).get()
                .extracting(r -> r.query().savedQueryId()).isEqualTo("sq-1");
        assertThat(repository.findByHash("t", "alice", SavedQueryFixtures.sha256Hex(oneSpace))).get()
                .extracting(r -> r.query().savedQueryId()).isEqualTo("sq-2");

        assertThatThrownBy(() -> repository.save(SavedQueryFixtures.withSql("sq-3", "t", "alice", twoSpaces, BASE)))
                .isInstanceOf(SavedQueryConflictException.class);
        assertThat(repository.findInTenant("t", "sq-3")).isEmpty();

        repository.save(SavedQueryFixtures.withSql("sq-4", "t", "bob", twoSpaces, BASE));
        repository.save(SavedQueryFixtures.withSql("sq-5", "other", "alice", twoSpaces, BASE));
        assertThat(repository.findByHash("t", "bob", SavedQueryFixtures.sha256Hex(twoSpaces))).get()
                .extracting(r -> r.query().savedQueryId()).isEqualTo("sq-4");
    }

    @Test
    void listPaginatesWithIsoCursorAndScopesByTenant() {
        repository.save(SavedQueryFixtures.record("sq-a", "t", "alice", "Alpha report", "SELECT 1 /* a */", BASE));
        repository.save(SavedQueryFixtures.record("sq-b", "t", "alice", "Beta report", "SELECT 1 /* b */",
                BASE.plusSeconds(1)));
        repository.save(SavedQueryFixtures.record("sq-c", "t", "alice", "Gamma report", "SELECT 1 /* c */",
                BASE.plusSeconds(2)));
        repository.save(SavedQueryFixtures.record("sq-d", "t", "alice", "Delta report", "SELECT 1 /* d */",
                BASE.plusSeconds(3)));
        repository.save(SavedQueryFixtures.record("sq-e", "other", "alice", "Epsilon report", "SELECT 1 /* e */",
                BASE.plusSeconds(4)));

        List<SavedQueryRecord> first = repository.listInTenant("t", 2, null, null);
        assertThat(first).extracting(r -> r.query().savedQueryId()).containsExactly("sq-d", "sq-c");

        SavedQueryRecord last = first.get(1);
        List<SavedQueryRecord> second = repository.listInTenant("t", 2,
                last.query().lastUsedAt() + "|" + last.query().savedQueryId(), null);
        assertThat(second).extracting(r -> r.query().savedQueryId()).containsExactly("sq-b", "sq-a");

        // Null and blank tenants both mean the deployment-wide library, which never
        // sees another tenant's favorites.
        repository.save(SavedQueryFixtures.record("sq-f", null, "alice", "Deployment report", "SELECT 1 /* f */",
                BASE.plusSeconds(5)));
        assertThat(repository.listInTenant(null, 10, null, null)).extracting(r -> r.query().savedQueryId())
                .containsExactly("sq-f");
        assertThat(repository.listInTenant("", 10, null, null)).extracting(r -> r.query().savedQueryId())
                .containsExactly("sq-f");
        assertThat(repository.listInTenant("other", 10, null, null)).extracting(r -> r.query().savedQueryId())
                .containsExactly("sq-e");
    }

    @Test
    void listQueryFilterIsCaseInsensitiveOverNameAndActorAndEscapesWildcards() {
        repository.save(SavedQueryFixtures.record("sq-1", "t", "Alice Cooper", "Top 100% report", "SELECT 1", BASE));
        repository.save(SavedQueryFixtures.record("sq-2", "t", "bob", "a_b daily", "SELECT 2", BASE.plusSeconds(1)));

        assertThat(repository.listInTenant("t", 10, null, "100%")).extracting(r -> r.query().savedQueryId())
                .containsExactly("sq-1");
        assertThat(repository.listInTenant("t", 10, null, "1005")).isEmpty();
        assertThat(repository.listInTenant("t", 10, null, "a_b")).extracting(r -> r.query().savedQueryId())
                .containsExactly("sq-2");
        assertThat(repository.listInTenant("t", 10, null, "ALICE")).extracting(r -> r.query().savedQueryId())
                .containsExactly("sq-1");
        assertThat(repository.listInTenant("t", 10, null, "daily")).extracting(r -> r.query().savedQueryId())
                .containsExactly("sq-2");
        assertThat(repository.listInTenant("t", 10, null, "nothing-matches")).isEmpty();
        // The filter never reaches into sql_text.
        assertThat(repository.listInTenant("t", 10, null, "SELECT")).isEmpty();
    }

    @Test
    void renameKeepsRunStateWhileSqlEditClearsItAndRefreshesTheHash() {
        repository.save(SavedQueryFixtures.record("sq-1", "t", "alice", BASE));
        repository.recordRunQueued("sq-1", "rep-1", "alice", BASE.plusSeconds(5));

        SavedQueryRecord original = repository.findInTenant("t", "sq-1").orElseThrow();
        SavedQuery renamed = new SavedQuery(original.query().savedQueryId(), original.query().tenantId(),
                original.query().actorId(), "Renamed favorite", original.query().sql(), original.query().format(),
                original.query().createdAt(), BASE.plusSeconds(6), original.query().lastUsedAt(),
                original.query().lastRunAt(), original.query().lastReportId(), original.query().lastRunBy(),
                original.query().lastRunStatus(), original.query().lastErrorCode(), original.query().lastErrorMessage(),
                false);
        repository.update(new SavedQueryRecord(renamed, original.sqlHash()), false);

        SavedQuery afterRename = repository.findInTenant("t", "sq-1").orElseThrow().query();
        assertThat(afterRename.name()).isEqualTo("Renamed favorite");
        assertThat(afterRename.updatedAt()).isEqualTo(BASE.plusSeconds(6));
        assertThat(afterRename.lastRunStatus()).isEqualTo(ReportStatus.QUEUED);
        assertThat(afterRename.lastReportId()).isEqualTo("rep-1");

        String newSql = "SELECT region FROM customers";
        String newHash = SavedQueryFixtures.sha256Hex(newSql);
        SavedQuery edited = new SavedQuery(afterRename.savedQueryId(), afterRename.tenantId(), afterRename.actorId(),
                afterRename.name(), newSql, afterRename.format(), afterRename.createdAt(), BASE.plusSeconds(7),
                afterRename.lastUsedAt(), afterRename.lastRunAt(), afterRename.lastReportId(), afterRename.lastRunBy(),
                afterRename.lastRunStatus(), afterRename.lastErrorCode(), afterRename.lastErrorMessage(), false);
        repository.update(new SavedQueryRecord(edited, newHash), true);

        SavedQuery afterEdit = repository.findInTenant("t", "sq-1").orElseThrow().query();
        assertThat(afterEdit.sql()).isEqualTo(newSql);
        assertThat(afterEdit.lastRunStatus()).isNull();
        assertThat(afterEdit.lastReportId()).isNull();
        assertThat(afterEdit.lastRunAt()).isNull();
        assertThat(repository.findByHash("t", "alice", newHash)).isPresent();
        assertThat(repository.findByHash("t", "alice", original.sqlHash())).isEmpty();
    }

    @Test
    void editingSqlToAnotherFavoriteOfTheSameCreatorConflicts() {
        repository.save(SavedQueryFixtures.withSql("sq-1", "t", "alice", "SELECT 1 /* one */", BASE));
        repository.save(SavedQueryFixtures.withSql("sq-2", "t", "alice", "SELECT 2 /* two */", BASE));
        SavedQueryRecord target = repository.findInTenant("t", "sq-2").orElseThrow();

        String duplicateSql = "SELECT 1 /* one */";
        SavedQuery conflicting = new SavedQuery(target.query().savedQueryId(), target.query().tenantId(),
                target.query().actorId(), target.query().name(), duplicateSql, target.query().format(),
                target.query().createdAt(), BASE.plusSeconds(1), target.query().lastUsedAt(),
                target.query().lastRunAt(), target.query().lastReportId(), target.query().lastRunBy(),
                target.query().lastRunStatus(), target.query().lastErrorCode(), target.query().lastErrorMessage(),
                false);

        assertThatThrownBy(() -> repository
                .update(new SavedQueryRecord(conflicting, SavedQueryFixtures.sha256Hex(duplicateSql)), true))
                        .isInstanceOf(SavedQueryConflictException.class);

        assertThat(repository.findInTenant("t", "sq-2").orElseThrow().query().sql()).isEqualTo("SELECT 2 /* two */");
        assertThat(repository.findByHash("t", "alice", SavedQueryFixtures.sha256Hex(duplicateSql))).get()
                .extracting(r -> r.query().savedQueryId()).isEqualTo("sq-1");
    }

    @Test
    void runWritesCoverQueuedConditionalFinishAndRejection() {
        repository.save(SavedQueryFixtures.record("sq-1", "t", "alice", BASE));

        repository.recordRunQueued("sq-1", "rep-1", "alice", BASE.plusSeconds(5));
        SavedQuery queued = repository.findInTenant("t", "sq-1").orElseThrow().query();
        assertThat(queued.lastRunStatus()).isEqualTo(ReportStatus.QUEUED);
        assertThat(queued.lastReportId()).isEqualTo("rep-1");
        assertThat(queued.lastRunBy()).isEqualTo("alice");
        assertThat(queued.lastRunAt()).isEqualTo(BASE.plusSeconds(5));
        assertThat(queued.lastUsedAt()).isEqualTo(BASE.plusSeconds(5));
        assertThat(queued.lastErrorCode()).isNull();

        // A terminal write for a report id that is no longer linked loses.
        assertThat(repository.updateLastRun("sq-1", "rep-2", ReportStatus.READY, null, null)).isFalse();
        assertThat(repository.findInTenant("t", "sq-1").orElseThrow().query().lastRunStatus())
                .isEqualTo(ReportStatus.QUEUED);

        assertThat(repository.updateLastRun("sq-1", "rep-1", ReportStatus.READY, null, null)).isTrue();
        SavedQuery ready = repository.findInTenant("t", "sq-1").orElseThrow().query();
        assertThat(ready.lastRunStatus()).isEqualTo(ReportStatus.READY);
        assertThat(ready.lastReportId()).isEqualTo("rep-1");

        repository.recordRunRejected("sq-1", "bob", BASE.plusSeconds(9), "QUERY_REJECTED",
                "violations: STAR_SELECT_DENIED");
        SavedQuery rejected = repository.findInTenant("t", "sq-1").orElseThrow().query();
        assertThat(rejected.lastRunStatus()).isEqualTo(ReportStatus.FAILED);
        assertThat(rejected.lastErrorCode()).isEqualTo("QUERY_REJECTED");
        assertThat(rejected.lastErrorMessage()).isEqualTo("violations: STAR_SELECT_DENIED");
        assertThat(rejected.lastReportId()).isNull();
        assertThat(rejected.lastRunBy()).isEqualTo("bob");
        assertThat(rejected.lastUsedAt()).isEqualTo(BASE.plusSeconds(9));
    }

    @Test
    void markStaleRunsFailedOnlyTouchesNonTerminalFavorites() {
        repository.save(SavedQueryFixtures.record("sq-q", "t", "alice", BASE));
        repository.save(SavedQueryFixtures.record("sq-g", "t", "alice", BASE));
        repository.save(SavedQueryFixtures.record("sq-r", "t", "alice", BASE));
        repository.recordRunQueued("sq-q", "rep-q", "alice", BASE.plusSeconds(1));
        repository.recordRunQueued("sq-g", "rep-g", "alice", BASE.plusSeconds(2));
        repository.updateLastRun("sq-g", "rep-g", ReportStatus.GENERATING, null, null);
        repository.recordRunQueued("sq-r", "rep-r", "alice", BASE.plusSeconds(3));
        repository.updateLastRun("sq-r", "rep-r", ReportStatus.READY, null, null);

        assertThat(repository.markStaleRunsFailed(BASE.plusSeconds(60))).isEqualTo(2);

        SavedQuery stale = repository.findInTenant("t", "sq-q").orElseThrow().query();
        assertThat(stale.lastRunStatus()).isEqualTo(ReportStatus.FAILED);
        assertThat(stale.lastErrorCode()).isEqualTo("WORKER_RESTARTED");
        assertThat(stale.lastRunAt()).isEqualTo(BASE.plusSeconds(1));
        assertThat(repository.findInTenant("t", "sq-g").orElseThrow().query().lastRunStatus())
                .isEqualTo(ReportStatus.FAILED);
        assertThat(repository.findInTenant("t", "sq-r").orElseThrow().query().lastRunStatus())
                .isEqualTo(ReportStatus.READY);
    }

    @Test
    void reconciliationClearsOnlyDanglingReportLinks() {
        repository.save(SavedQueryFixtures.record("sq-1", "t", "alice", BASE));
        repository.save(SavedQueryFixtures.record("sq-2", "t", "alice", BASE));
        repository.recordRunQueued("sq-1", "rep-1", "alice", BASE.plusSeconds(1));

        assertThat(repository.findWithLastReport()).extracting(r -> r.query().savedQueryId()).containsExactly("sq-1");

        repository.clearLastReport("sq-1");
        assertThat(repository.findWithLastReport()).isEmpty();
        SavedQuery cleared = repository.findInTenant("t", "sq-1").orElseThrow().query();
        assertThat(cleared.lastReportId()).isNull();
        assertThat(cleared.lastRunStatus()).isEqualTo(ReportStatus.QUEUED);
    }

    @Test
    void deleteIsScopedToTenantAndCreator() {
        String sql = "SELECT 1 /* delete me */";
        repository.save(SavedQueryFixtures.withSql("sq-1", "t", "alice", sql, BASE));

        assertThat(repository.delete("t", "bob", "sq-1")).isFalse();
        assertThat(repository.delete("other", "alice", "sq-1")).isFalse();
        assertThat(repository.findInTenant("t", "sq-1")).isPresent();

        assertThat(repository.delete("t", "alice", "sq-1")).isTrue();
        assertThat(repository.findInTenant("t", "sq-1")).isEmpty();
        assertThat(repository.delete("t", "alice", "sq-1")).isFalse();

        // The unique index was freed with the row, so the same SQL can be saved again.
        repository.save(SavedQueryFixtures.withSql("sq-2", "t", "alice", sql, BASE));
        assertThat(repository.findByHash("t", "alice", SavedQueryFixtures.sha256Hex(sql))).get()
                .extracting(r -> r.query().savedQueryId()).isEqualTo("sq-2");
    }

    @Test
    void listAllInTenantFiltersByFieldsAndKeepsSqlUnsearchable() {
        SavedQueryRecord a = new SavedQueryRecord(
                new SavedQuery("sq-1", "t", "alice", "Cairo revenue", "SELECT city FROM shipments", ReportFormat.XLSX,
                        BASE, BASE.plusSeconds(10), BASE.plusSeconds(20), null, null, null, null, null, null, false),
                SavedQueryFixtures.sha256Hex("SELECT city FROM shipments"));
        SavedQueryRecord b = new SavedQueryRecord(
                new SavedQuery("sq-2", "t", "bob", "Overdue invoices", "SELECT id FROM invoices", ReportFormat.CSV,
                        BASE.plusSeconds(30), BASE.plusSeconds(40), BASE.plusSeconds(50), BASE.plusSeconds(50), "rep-1",
                        "bob", ReportStatus.FAILED, "SQL_SCHEMA_MISMATCH", "bad col", false),
                SavedQueryFixtures.sha256Hex("SELECT id FROM invoices"));
        SavedQueryRecord c = new SavedQueryRecord(
                new SavedQuery("sq-3", "t", "alice", "Ready CSV", "SELECT id FROM hubs", ReportFormat.CSV,
                        BASE.plusSeconds(60), BASE.plusSeconds(70), BASE.plusSeconds(80), BASE.plusSeconds(80), "rep-2",
                        "alice", ReportStatus.READY, null, null, false),
                SavedQueryFixtures.sha256Hex("SELECT id FROM hubs"));
        repository.save(a);
        repository.save(b);
        repository.save(c);

        assertThat(repository.distinctCreatorsInTenant("t")).containsExactly("alice", "bob");
        assertThat(repository.countAttentionInTenant("t")).isEqualTo(1);

        // q never matches sql_text ("shipments" or "invoices" in SQL body only)
        assertThat(repository.listAllInTenant("t", new SavedQueryRepository.Filter("shipments", null, null, null, null,
                null, null, null, null, null, null, null, false))).isEmpty();

        assertThat(
                repository.listAllInTenant("t",
                        new SavedQueryRepository.Filter(null, null, null, null, null, null, null, ReportFormat.XLSX,
                                null, null, null, null, false))).extracting(r -> r.query().savedQueryId())
                                        .containsExactly("sq-1");

        assertThat(repository.listAllInTenant("t",
                new SavedQueryRepository.Filter(null, BASE.plusSeconds(25), BASE.plusSeconds(65), null, null, null,
                        null, null, null, "alice", null, null, false))).extracting(r -> r.query().savedQueryId())
                                .containsExactly("sq-3");

        assertThat(repository.listAllInTenant("t",
                new SavedQueryRepository.Filter(null, null, null, null, null, null, null, null, null, null, null,
                        new SavedQueryRepository.RunStatusFilter.Never(), false)))
                                .extracting(r -> r.query().savedQueryId()).containsExactly("sq-1");

        assertThat(repository.listAllInTenant("t",
                new SavedQueryRepository.Filter(null, null, null, null, null, null, null, null, null, null, null,
                        new SavedQueryRepository.RunStatusFilter.Status(ReportStatus.READY), false)))
                                .extracting(r -> r.query().savedQueryId()).containsExactly("sq-3");

        assertThat(repository.listAllInTenant("t", new SavedQueryRepository.Filter(null, null, null, null, null, null,
                null, null, null, null, null, null, true))).extracting(r -> r.query().savedQueryId())
                        .containsExactly("sq-2");
    }

    private static void createSavedQueriesTable(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS nabeh_saved_queries (
                    saved_query_id VARCHAR(64) PRIMARY KEY,
                    tenant_id VARCHAR(64) NOT NULL DEFAULT '',
                    actor_id VARCHAR(255) NOT NULL,
                    name VARCHAR(120) NOT NULL,
                    sql_text TEXT NOT NULL,
                    sql_hash CHAR(64) NOT NULL,
                    format VARCHAR(16) NOT NULL,
                    created_at TIMESTAMP NOT NULL,
                    updated_at TIMESTAMP NOT NULL,
                    last_used_at TIMESTAMP NOT NULL,
                    last_run_at TIMESTAMP NULL,
                    last_report_id VARCHAR(64) NULL,
                    last_run_by VARCHAR(255) NULL,
                    last_run_status VARCHAR(16) NULL,
                    last_error_code VARCHAR(32) NULL,
                    last_error_message TEXT NULL
                )
                """);
        jdbc.execute(
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_nabeh_saved_queries_hash ON nabeh_saved_queries (tenant_id, actor_id, sql_hash)");
    }
}
