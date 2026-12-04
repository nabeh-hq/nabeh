package io.github.nabehhq.nabeh.history;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.history.ChatHistoryException.Kind;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatHeader;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatList;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatSummary;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.history.ChatRecords.Transcript;

/**
 * JDBC chats on the shared persistence datasource. PostgreSQL and H2 use the natural primary key. MySQL and MariaDB use
 * a SHA-256 {@code scope_key} so a prefixed key cannot reject a second actor.
 */
public final class JdbcChatHistoryStore implements ChatHistoryStore {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Dialect dialect;

    public JdbcChatHistoryStore(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.dialect = dialect(dataSource);
    }

    @Override
    public Instant clock() {
        Timestamp stamp = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP", Timestamp.class);
        if (stamp == null) {
            throw new IllegalStateException("persistence clock returned null");
        }
        return stamp.toInstant();
    }

    @Override
    public AppendResult append(CallerScope scope, String conversationId, Instant askedAt, StoredTurn turn) {
        return transactions.execute(status -> appendInTransaction(status, scope, conversationId, askedAt, turn));
    }

    private AppendResult appendInTransaction(TransactionStatus status, CallerScope scope, String conversationId,
            Instant askedAt, StoredTurn turn) {
        String tenant = tenant(scope);
        String actor = scope.actorId();
        Instant deletedAt = tombstone(tenant, actor, conversationId);
        if (deletedAt != null && !deletedAt.isBefore(askedAt)) {
            return AppendResult.skipped();
        }
        if (deletedAt != null) {
            jdbc.update(dialect.deleteTombstone, tenant, actor, conversationId);
        }
        Instant createdAt = turn.createdAt() == null ? clock() : turn.createdAt();
        boolean created = insertChat(status, tenant, actor, conversationId, trimTitle(turn.question()), createdAt);
        String messageId = turn.messageId() == null || turn.messageId().isBlank() ? UUID.randomUUID().toString()
                : turn.messageId();
        if (dialect.scoped) {
            jdbc.update(dialect.insertMessage, messageId, scopeKey(tenant, actor, conversationId), conversationId,
                    tenant, actor, turn.question(), turn.outcome(), turn.sql(), turn.explanation(), turn.answer(),
                    turn.errorCode(), clip(turn.errorMessage(), 2000), turn.rowCount(), turn.previewTruncated(),
                    turn.previewJson(), Timestamp.from(createdAt), turn.continuation(), turn.paginationJson(),
                    turn.cursorId());
        } else {
            jdbc.update(dialect.insertMessage, messageId, conversationId, tenant, actor, turn.question(),
                    turn.outcome(), turn.sql(), turn.explanation(), turn.answer(), turn.errorCode(),
                    clip(turn.errorMessage(), 2000), turn.rowCount(), turn.previewTruncated(), turn.previewJson(),
                    Timestamp.from(createdAt), turn.continuation(), turn.paginationJson(), turn.cursorId());
        }
        return AppendResult.stored(created);
    }

    /**
     * Inserts the chat, or updates {@code updated_at} when a concurrent ask already created it. The savepoint keeps the
     * message insert in the same transaction after a duplicate key.
     */
    private boolean insertChat(TransactionStatus status, String tenant, String actor, String conversationId,
            String title, Instant createdAt) {
        Object savepoint = status.createSavepoint();
        try {
            if (dialect.scoped) {
                jdbc.update(dialect.insertChat, scopeKey(tenant, actor, conversationId), conversationId, tenant, actor,
                        title, false, false, Timestamp.from(createdAt), Timestamp.from(createdAt));
            } else {
                jdbc.update(dialect.insertChat, conversationId, tenant, actor, title, false, false,
                        Timestamp.from(createdAt), Timestamp.from(createdAt));
            }
            status.releaseSavepoint(savepoint);
            return true;
        } catch (DuplicateKeyException ex) {
            status.rollbackToSavepoint(savepoint);
            jdbc.update(dialect.touchChat, Timestamp.from(createdAt), tenant, actor, conversationId);
            return false;
        }
    }

    @Override
    public ChatList list(CallerScope scope, int limit, @Nullable String cursor, @Nullable String query) {
        String tenant = tenant(scope);
        String actor = scope.actorId();
        String like = likePattern(query);
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(dialect.listBase);
        args.add(tenant);
        args.add(actor);
        if (like != null) {
            sql.append(" AND LOWER(title) LIKE ? ESCAPE '\\'");
            args.add(like);
        }
        if (cursor != null && !cursor.isBlank()) {
            Cursor mark = Cursor.parse(cursor);
            sql.append(
                    " AND (pinned < ? OR (pinned = ? AND updated_at < ?) OR (pinned = ? AND updated_at = ? AND conversation_id < ?))");
            args.add(mark.pinned());
            args.add(mark.pinned());
            args.add(Timestamp.from(mark.updatedAt()));
            args.add(mark.pinned());
            args.add(Timestamp.from(mark.updatedAt()));
            args.add(mark.conversationId());
        }
        sql.append(" ORDER BY pinned DESC, updated_at DESC, conversation_id DESC LIMIT ").append(limit + 1);
        List<ChatSummary> rows = jdbc.query(sql.toString(),
                (rs, row) -> new ChatSummary(rs.getString("conversation_id"), rs.getString("title"),
                        rs.getBoolean("pinned"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()),
                args.toArray());
        if (rows.size() <= limit) {
            return new ChatList(List.copyOf(rows), null);
        }
        List<ChatSummary> page = List.copyOf(rows.subList(0, limit));
        return new ChatList(page, Cursor.of(page.get(page.size() - 1)));
    }

    @Override
    public Transcript transcript(CallerScope scope, String conversationId, int limit, @Nullable String before) {
        ChatHeader chat = loadHeader(scope, conversationId);
        if (chat == null) {
            throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
        }
        String tenant = tenant(scope);
        List<StoredTurn> newestFirst;
        if (before == null || before.isBlank()) {
            newestFirst = newest(tenant, scope.actorId(), conversationId, limit + 1, null, null);
        } else {
            StoredTurn anchor = findMessage(tenant, scope.actorId(), conversationId, before);
            if (anchor == null) {
                throw new ChatHistoryException(Kind.BAD_REQUEST, "before is not a message in this chat");
            }
            newestFirst = newest(tenant, scope.actorId(), conversationId, limit + 1, anchor.createdAt(),
                    anchor.messageId());
        }
        boolean more = newestFirst.size() > limit;
        if (more) {
            newestFirst = newestFirst.subList(0, limit);
        }
        List<StoredTurn> page = new ArrayList<>(newestFirst);
        Collections.reverse(page);
        String older = more && !page.isEmpty() ? page.get(0).messageId() : null;
        return new Transcript(chat, List.copyOf(page), older);
    }

    @Override
    public void patch(CallerScope scope, String conversationId, @Nullable String title, @Nullable Boolean pinned) {
        final String trimmed;
        if (title != null) {
            trimmed = title.trim();
            if (trimmed.isEmpty() || trimmed.length() > 80) {
                throw new ChatHistoryException(Kind.BAD_REQUEST, "title must be 1..80 characters");
            }
        } else {
            trimmed = null;
        }
        if (trimmed == null && pinned == null) {
            if (loadHeader(scope, conversationId) == null) {
                throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
            }
            return;
        }
        transactions.executeWithoutResult(status -> {
            if (loadHeader(scope, conversationId) == null) {
                throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
            }
            Timestamp now = Timestamp.from(clock());
            if (trimmed != null) {
                int updated = jdbc.update(
                        "UPDATE nabeh_chat SET title = ?, title_user_set = ?, updated_at = ? "
                                + "WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                        trimmed, true, now, tenant(scope), scope.actorId(), conversationId);
                if (updated == 0) {
                    throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
                }
            }
            if (pinned != null) {
                int updated = jdbc.update(
                        "UPDATE nabeh_chat SET pinned = ?, updated_at = ? WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                        pinned, now, tenant(scope), scope.actorId(), conversationId);
                if (updated == 0) {
                    throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
                }
            }
        });
    }

    @Override
    public boolean delete(CallerScope scope, String conversationId) {
        Boolean removed = transactions.execute(status -> {
            if (loadHeader(scope, conversationId) == null) {
                return false;
            }
            String tenant = tenant(scope);
            jdbc.update(dialect.deleteMessages, tenant, scope.actorId(), conversationId);
            jdbc.update(dialect.deleteChat, tenant, scope.actorId(), conversationId);
            jdbc.update(dialect.deleteTombstone, tenant, scope.actorId(), conversationId);
            Instant deletedAt = clock();
            if (dialect.scoped) {
                jdbc.update(dialect.insertTombstone, scopeKey(tenant, scope.actorId(), conversationId), conversationId,
                        tenant, scope.actorId(), Timestamp.from(deletedAt));
            } else {
                jdbc.update(dialect.insertTombstone, conversationId, tenant, scope.actorId(),
                        Timestamp.from(deletedAt));
            }
            return true;
        });
        return Boolean.TRUE.equals(removed);
    }

    @Override
    public boolean markContextCleared(CallerScope scope, String conversationId) {
        int updated = jdbc.update(
                "UPDATE nabeh_chat SET context_cleared_at = ? WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                Timestamp.from(clock()), tenant(scope), scope.actorId(), conversationId);
        return updated > 0;
    }

    @Override
    public boolean restoreContext(CallerScope scope, String conversationId) {
        if (loadHeader(scope, conversationId) == null) {
            return false;
        }
        jdbc.update(
                "UPDATE nabeh_chat SET context_cleared_at = NULL WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                tenant(scope), scope.actorId(), conversationId);
        return true;
    }

    @Override
    public List<StoredTurn> seedTurns(CallerScope scope, String conversationId, int maxTurns) {
        ChatHeader chat = loadHeader(scope, conversationId);
        if (chat == null) {
            throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM nabeh_chat_message WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? "
                        + "AND outcome = 'SUCCESS' AND sql_text IS NOT NULL AND is_continuation = ?");
        args.add(tenant(scope));
        args.add(scope.actorId());
        args.add(conversationId);
        args.add(false);
        if (chat.contextClearedAt() != null) {
            sql.append(" AND created_at > ?");
            args.add(Timestamp.from(chat.contextClearedAt()));
        }
        sql.append(" ORDER BY created_at DESC, message_id DESC LIMIT ").append(sqlLimit(maxTurns));
        List<StoredTurn> newest = jdbc.query(sql.toString(), this::mapTurn, args.toArray());
        List<StoredTurn> oldest = new ArrayList<>(newest);
        Collections.reverse(oldest);
        return List.copyOf(oldest);
    }

    @Override
    public Optional<StoredTurn> latestInContextTurn(CallerScope scope, String conversationId) {
        ChatHeader chat = loadHeader(scope, conversationId);
        if (chat == null) {
            return Optional.empty();
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM nabeh_chat_message WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? "
                        + "AND outcome = 'SUCCESS' AND pagination_json IS NOT NULL "
                        + "AND sql_text IS NOT NULL AND TRIM(sql_text) <> ''");
        args.add(tenant(scope));
        args.add(scope.actorId());
        args.add(conversationId);
        if (chat.contextClearedAt() != null) {
            sql.append(" AND created_at > ?");
            args.add(Timestamp.from(chat.contextClearedAt()));
        }
        sql.append(" ORDER BY created_at DESC, message_id DESC LIMIT 1");
        List<StoredTurn> rows = jdbc.query(sql.toString(), this::mapTurn, args.toArray());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private static final String NARROW_TURN_COLUMNS = "SELECT message_id, row_count, preview_truncated, "
            + "pagination_json, pagination_version FROM nabeh_chat_message ";

    @Override
    public Optional<PaginatedTurnRef> findPaginatedTurnByCursorId(CallerScope scope, String conversationId,
            String cursorId) {
        ChatHeader chat = loadHeader(scope, conversationId);
        if (chat == null) {
            return Optional.empty();
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                NARROW_TURN_COLUMNS + "WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? AND cursor_id = ? "
                        + "AND outcome = 'SUCCESS' AND sql_text IS NOT NULL AND TRIM(sql_text) <> ''");
        args.add(tenant(scope));
        args.add(scope.actorId());
        args.add(conversationId);
        args.add(cursorId);
        if (chat.contextClearedAt() != null) {
            sql.append(" AND created_at > ?");
            args.add(Timestamp.from(chat.contextClearedAt()));
        }
        sql.append(" ORDER BY created_at DESC, message_id DESC LIMIT 1");
        List<PaginatedTurnRef> rows = jdbc.query(sql.toString(), this::mapRef, args.toArray());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<PaginatedTurnRef> findPaginatedTurnByMessageId(CallerScope scope, String conversationId,
            String messageId) {
        List<PaginatedTurnRef> rows = jdbc.query(
                NARROW_TURN_COLUMNS + "WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? AND message_id = ? "
                        + "AND pagination_json IS NOT NULL",
                this::mapRef, tenant(scope), scope.actorId(), conversationId, messageId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public boolean updateTurnPagination(CallerScope scope, String conversationId, String messageId,
            int expectedPaginationVersion, int rowCount, boolean previewTruncated, String paginationJson,
            @Nullable String answer) {
        int updated;
        if (answer != null) {
            updated = jdbc.update(
                    "UPDATE nabeh_chat_message SET row_count = ?, preview_truncated = ?, "
                            + "pagination_json = ?, answer = ?, pagination_version = pagination_version + 1 "
                            + "WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? AND message_id = ? "
                            + "AND pagination_version = ?",
                    rowCount, previewTruncated, paginationJson, answer, tenant(scope), scope.actorId(), conversationId,
                    messageId, expectedPaginationVersion);
        } else {
            updated = jdbc.update(
                    "UPDATE nabeh_chat_message SET row_count = ?, preview_truncated = ?, "
                            + "pagination_json = ?, pagination_version = pagination_version + 1 "
                            + "WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? AND message_id = ? "
                            + "AND pagination_version = ?",
                    rowCount, previewTruncated, paginationJson, tenant(scope), scope.actorId(), conversationId,
                    messageId, expectedPaginationVersion);
        }
        return updated > 0;
    }

    private PaginatedTurnRef mapRef(ResultSet rs, int row) throws SQLException {
        return new PaginatedTurnRef(rs.getString("message_id"), intOrNull(rs, "row_count"),
                rs.getBoolean("preview_truncated"), rs.getString("pagination_json"), rs.getInt("pagination_version"));
    }

    @Override
    public List<DeletedChat> expired(Instant cutoff, int limit) {
        List<DeletedChat> due = jdbc.query(
                "SELECT tenant_id, actor_id, conversation_id FROM nabeh_chat WHERE updated_at < ? "
                        + "ORDER BY updated_at LIMIT " + sqlLimit(limit),
                (rs, i) -> new DeletedChat(
                        new CallerScope(rs.getString("actor_id"), blankToNull(rs.getString("tenant_id"))),
                        rs.getString("conversation_id")),
                Timestamp.from(cutoff));
        return List.copyOf(due);
    }

    @Override
    public boolean replaceGeneratedTitle(CallerScope scope, String conversationId, String title) {
        int updated = jdbc.update(
                "UPDATE nabeh_chat SET title = ? WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? AND title_user_set = ?",
                trimTitle(title), tenant(scope), scope.actorId(), conversationId, false);
        return updated > 0;
    }

    private @Nullable ChatHeader loadHeader(CallerScope scope, String conversationId) {
        List<ChatHeader> rows = jdbc.query(
                "SELECT conversation_id, title, pinned, context_cleared_at, created_at, updated_at FROM nabeh_chat "
                        + "WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                (rs, row) -> new ChatHeader(rs.getString("conversation_id"), rs.getString("title"),
                        rs.getBoolean("pinned"), instantOrNull(rs, "context_cleared_at"),
                        rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()),
                tenant(scope), scope.actorId(), conversationId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private @Nullable Instant tombstone(String tenant, String actor, String conversationId) {
        List<Instant> rows = jdbc.query(dialect.selectTombstone, (rs, row) -> rs.getTimestamp("deleted_at").toInstant(),
                tenant, actor, conversationId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<StoredTurn> newest(String tenant, String actor, String conversationId, int limit,
            @Nullable Instant beforeTime, @Nullable String beforeId) {
        String sql = "SELECT * FROM nabeh_chat_message WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?";
        List<Object> args = new ArrayList<>(List.of(tenant, actor, conversationId));
        if (beforeTime != null) {
            sql += " AND (created_at < ? OR (created_at = ? AND message_id < ?))";
            args.add(Timestamp.from(beforeTime));
            args.add(Timestamp.from(beforeTime));
            args.add(beforeId);
        }
        sql += " ORDER BY created_at DESC, message_id DESC LIMIT " + sqlLimit(limit);
        return jdbc.query(sql, this::mapTurn, args.toArray());
    }

    private static int sqlLimit(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive: " + limit);
        }
        return limit;
    }

    private @Nullable StoredTurn findMessage(String tenant, String actor, String conversationId, String messageId) {
        List<StoredTurn> rows = jdbc.query(
                "SELECT * FROM nabeh_chat_message WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ? AND message_id = ?",
                this::mapTurn, tenant, actor, conversationId, messageId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private StoredTurn mapTurn(ResultSet rs, int row) throws SQLException {
        return new StoredTurn(rs.getString("message_id"), rs.getString("question"), rs.getString("outcome"),
                rs.getString("sql_text"), rs.getString("explanation"), rs.getString("answer"),
                rs.getString("error_code"), rs.getString("error_message"), intOrNull(rs, "row_count"),
                rs.getBoolean("preview_truncated"), rs.getString("preview_json"),
                rs.getTimestamp("created_at").toInstant(), rs.getBoolean("is_continuation"),
                rs.getString("pagination_json"), rs.getString("cursor_id"), rs.getInt("pagination_version"));
    }

    private static @Nullable Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static @Nullable Instant instantOrNull(ResultSet rs, String column) throws SQLException {
        Timestamp stamp = rs.getTimestamp(column);
        return stamp == null ? null : stamp.toInstant();
    }

    static String tenant(CallerScope scope) {
        return scope.tenantId() == null ? "" : scope.tenantId();
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static @Nullable String clip(@Nullable String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }

    static String trimTitle(String question) {
        String trimmed = question == null ? "" : question.trim().replaceAll("\\s+", " ");
        if (trimmed.length() > 80) {
            return trimmed.substring(0, 80);
        }
        return trimmed.isEmpty() ? "New chat" : trimmed;
    }

    static @Nullable String likePattern(@Nullable String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        String escaped = query.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_",
                "\\_");
        return "%" + escaped + "%";
    }

    static String scopeKey(String tenant, String actor, String conversationId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(tenant.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(actor.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(conversationId.getBytes(StandardCharsets.UTF_8));
            byte[] bytes = digest.digest();
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static Dialect dialect(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            String normalized = product == null ? "" : product.toUpperCase(Locale.ROOT);
            if (normalized.contains("POSTGRES") || normalized.contains("H2")) {
                return Dialect.standard();
            }
            if (normalized.contains("MARIADB") || normalized.contains("MYSQL")) {
                return Dialect.mysql();
            }
            throw new UnsupportedDialectException(product);
        } catch (SQLException ex) {
            throw new IllegalStateException("Unable to inspect the persistence datasource dialect", ex);
        }
    }

    /** The persistence database is not one the chat tables can be created on. */
    static final class UnsupportedDialectException extends IllegalStateException {
        UnsupportedDialectException(String product) {
            super("Unsupported JDBC dialect for chat history: " + product
                    + ". Supported products are PostgreSQL, H2, MySQL and MariaDB.");
        }
    }

    private record Cursor(boolean pinned, Instant updatedAt, String conversationId) {
        static String of(ChatSummary row) {
            return (row.pinned() ? "1" : "0") + "|" + row.updatedAt() + "|" + row.conversationId();
        }

        static Cursor parse(String raw) {
            String[] parts = raw.split("\\|", 3);
            if (parts.length != 3 || (!"1".equals(parts[0]) && !"0".equals(parts[0]))) {
                throw new ChatHistoryException(Kind.BAD_REQUEST, "invalid cursor");
            }
            try {
                return new Cursor("1".equals(parts[0]), Instant.parse(parts[1]), parts[2]);
            } catch (RuntimeException ex) {
                throw new ChatHistoryException(Kind.BAD_REQUEST, "invalid cursor");
            }
        }
    }

    private record Dialect(boolean scoped, String insertChat, String touchChat, String insertMessage, String listBase,
            String deleteMessages, String deleteChat, String insertTombstone, String deleteTombstone,
            String selectTombstone) {
        static Dialect standard() {
            return new Dialect(false,
                    "INSERT INTO nabeh_chat (conversation_id, tenant_id, actor_id, title, pinned, title_user_set, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    "UPDATE nabeh_chat SET updated_at = ? WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "INSERT INTO nabeh_chat_message (message_id, conversation_id, tenant_id, actor_id, question, outcome, "
                            + "sql_text, explanation, answer, error_code, error_message, row_count, preview_truncated, preview_json, created_at, is_continuation, pagination_json, cursor_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "SELECT conversation_id, title, pinned, created_at, updated_at FROM nabeh_chat WHERE tenant_id = ? AND actor_id = ?",
                    "DELETE FROM nabeh_chat_message WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "DELETE FROM nabeh_chat WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "INSERT INTO nabeh_chat_tombstone (conversation_id, tenant_id, actor_id, deleted_at) VALUES (?, ?, ?, ?)",
                    "DELETE FROM nabeh_chat_tombstone WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "SELECT deleted_at FROM nabeh_chat_tombstone WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?");
        }

        static Dialect mysql() {
            return new Dialect(true,
                    "INSERT INTO nabeh_chat (scope_key, conversation_id, tenant_id, actor_id, title, pinned, title_user_set, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "UPDATE nabeh_chat SET updated_at = ? WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "INSERT INTO nabeh_chat_message (message_id, scope_key, conversation_id, tenant_id, actor_id, question, outcome, "
                            + "sql_text, explanation, answer, error_code, error_message, row_count, preview_truncated, preview_json, created_at, is_continuation, pagination_json, cursor_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    "SELECT conversation_id, title, pinned, created_at, updated_at FROM nabeh_chat WHERE tenant_id = ? AND actor_id = ?",
                    "DELETE FROM nabeh_chat_message WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "DELETE FROM nabeh_chat WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "INSERT INTO nabeh_chat_tombstone (scope_key, conversation_id, tenant_id, actor_id, deleted_at) VALUES (?, ?, ?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE deleted_at = VALUES(deleted_at), conversation_id = VALUES(conversation_id)",
                    "DELETE FROM nabeh_chat_tombstone WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?",
                    "SELECT deleted_at FROM nabeh_chat_tombstone WHERE tenant_id = ? AND actor_id = ? AND conversation_id = ?");
        }
    }
}
