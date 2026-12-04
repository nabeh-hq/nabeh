package io.github.nabehhq.nabeh.history;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.history.ChatHistoryException.Kind;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatHeader;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatList;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatSummary;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.history.ChatRecords.Transcript;

/**
 * Process-local chats. Lost on restart. One lock covers list, append, and delete.
 */
public final class InMemoryChatHistoryStore implements ChatHistoryStore {

    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, Chat> chats = new ConcurrentHashMap<>();
    private final Map<String, Instant> tombstones = new ConcurrentHashMap<>();

    public InMemoryChatHistoryStore() {
        this(Clock.systemUTC());
    }

    public InMemoryChatHistoryStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Instant clock() {
        return clock.instant();
    }

    @Override
    public AppendResult append(CallerScope scope, String conversationId, Instant askedAt, StoredTurn turn) {
        lock.lock();
        try {
            String key = key(scope, conversationId);
            Instant deletedAt = tombstones.get(key);
            if (deletedAt != null && !deletedAt.isBefore(askedAt)) {
                return AppendResult.skipped();
            }
            if (deletedAt != null) {
                tombstones.remove(key);
            }
            Chat chat = chats.get(key);
            boolean created = chat == null;
            Instant now = turn.createdAt() != null ? turn.createdAt() : clock.instant();
            if (created) {
                chat = new Chat();
                chat.title = trimTitle(turn.question());
                chat.createdAt = now;
                chats.put(key, chat);
            }
            chat.updatedAt = now;
            chat.messages.add(copy(turn, now));
            return AppendResult.stored(created);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public ChatList list(CallerScope scope, int limit, @Nullable String cursor, @Nullable String query) {
        lock.lock();
        try {
            String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            List<ChatSummary> rows = new ArrayList<>();
            for (Map.Entry<String, Chat> entry : chats.entrySet()) {
                if (!entry.getKey().startsWith(prefix(scope))) {
                    continue;
                }
                Chat chat = entry.getValue();
                if (!needle.isEmpty() && !chat.title.toLowerCase(Locale.ROOT).contains(needle)) {
                    continue;
                }
                rows.add(summary(conversationId(entry.getKey()), chat));
            }
            rows.sort(LIST_ORDER);
            int start = 0;
            if (cursor != null && !cursor.isBlank()) {
                Cursor mark = Cursor.parse(cursor);
                start = rows.size();
                for (int i = 0; i < rows.size(); i++) {
                    if (after(rows.get(i), mark)) {
                        start = i;
                        break;
                    }
                }
            }
            int end = Math.min(rows.size(), start + limit);
            List<ChatSummary> page = List.copyOf(rows.subList(start, end));
            String next = end < rows.size() ? Cursor.of(page.get(page.size() - 1)) : null;
            return new ChatList(page, next);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Transcript transcript(CallerScope scope, String conversationId, int limit, @Nullable String before) {
        lock.lock();
        try {
            Chat chat = require(scope, conversationId);
            List<StoredTurn> ordered = new ArrayList<>(chat.messages);
            ordered.sort(TURN_ORDER);
            List<StoredTurn> page;
            if (before == null || before.isBlank()) {
                int from = Math.max(0, ordered.size() - limit);
                page = List.copyOf(ordered.subList(from, ordered.size()));
            } else {
                int index = indexOf(ordered, before);
                if (index < 0) {
                    throw new ChatHistoryException(Kind.BAD_REQUEST, "before is not a message in this chat");
                }
                int from = Math.max(0, index - limit);
                page = List.copyOf(ordered.subList(from, index));
            }
            String older = null;
            if (!page.isEmpty()) {
                StoredTurn first = page.get(0);
                if (ordered.stream().anyMatch(turn -> before(turn, first))) {
                    older = first.messageId();
                }
            }
            return new Transcript(header(conversationId, chat), page, older);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void patch(CallerScope scope, String conversationId, @Nullable String title, @Nullable Boolean pinned) {
        lock.lock();
        try {
            Chat chat = require(scope, conversationId);
            if (title != null) {
                String trimmed = title.trim();
                if (trimmed.isEmpty() || trimmed.length() > 80) {
                    throw new ChatHistoryException(Kind.BAD_REQUEST, "title must be 1..80 characters");
                }
                chat.title = trimmed;
                chat.titleUserSet = true;
            }
            if (pinned != null) {
                chat.pinned = pinned;
            }
            if (title != null || pinned != null) {
                chat.updatedAt = clock.instant();
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean delete(CallerScope scope, String conversationId) {
        lock.lock();
        try {
            String key = key(scope, conversationId);
            if (chats.remove(key) == null) {
                return false;
            }
            tombstones.put(key, clock.instant());
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean markContextCleared(CallerScope scope, String conversationId) {
        lock.lock();
        try {
            Chat chat = chats.get(key(scope, conversationId));
            if (chat == null) {
                return false;
            }
            chat.contextClearedAt = clock.instant();
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean restoreContext(CallerScope scope, String conversationId) {
        lock.lock();
        try {
            Chat chat = chats.get(key(scope, conversationId));
            if (chat == null) {
                return false;
            }
            chat.contextClearedAt = null;
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<StoredTurn> seedTurns(CallerScope scope, String conversationId, int maxTurns) {
        lock.lock();
        try {
            Chat chat = require(scope, conversationId);
            List<StoredTurn> ordered = new ArrayList<>(chat.messages);
            ordered.sort(TURN_ORDER.reversed());
            List<StoredTurn> matches = new ArrayList<>();
            for (StoredTurn turn : ordered) {
                if (matches.size() >= maxTurns) {
                    break;
                }
                if (!"SUCCESS".equals(turn.outcome()) || turn.sql() == null || turn.continuation()) {
                    continue;
                }
                if (chat.contextClearedAt != null && !turn.createdAt().isAfter(chat.contextClearedAt)) {
                    continue;
                }
                matches.add(turn);
            }
            List<StoredTurn> oldestFirst = new ArrayList<>(matches);
            Collections.reverse(oldestFirst);
            return List.copyOf(oldestFirst);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<StoredTurn> latestInContextTurn(CallerScope scope, String conversationId) {
        lock.lock();
        try {
            Chat chat = chats.get(key(scope, conversationId));
            if (chat == null) {
                return Optional.empty();
            }
            List<StoredTurn> ordered = new ArrayList<>(chat.messages);
            ordered.sort(TURN_ORDER.reversed());
            for (StoredTurn turn : ordered) {
                if (!"SUCCESS".equals(turn.outcome()) || turn.paginationJson() == null || turn.sql() == null
                        || turn.sql().isBlank()) {
                    continue;
                }
                if (chat.contextClearedAt != null && !turn.createdAt().isAfter(chat.contextClearedAt)) {
                    continue;
                }
                return Optional.of(turn);
            }
            return Optional.empty();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<PaginatedTurnRef> findPaginatedTurnByCursorId(CallerScope scope, String conversationId,
            String cursorId) {
        lock.lock();
        try {
            Chat chat = chats.get(key(scope, conversationId));
            if (chat == null) {
                return Optional.empty();
            }
            List<StoredTurn> ordered = new ArrayList<>(chat.messages);
            ordered.sort(TURN_ORDER.reversed());
            for (StoredTurn turn : ordered) {
                if (!cursorId.equals(turn.cursorId()) || !"SUCCESS".equals(turn.outcome()) || turn.sql() == null
                        || turn.sql().isBlank() || turn.paginationJson() == null) {
                    continue;
                }
                if (chat.contextClearedAt != null && !turn.createdAt().isAfter(chat.contextClearedAt)) {
                    continue;
                }
                return Optional.of(ref(turn));
            }
            return Optional.empty();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Optional<PaginatedTurnRef> findPaginatedTurnByMessageId(CallerScope scope, String conversationId,
            String messageId) {
        lock.lock();
        try {
            Chat chat = chats.get(key(scope, conversationId));
            if (chat == null) {
                return Optional.empty();
            }
            for (StoredTurn turn : chat.messages) {
                if (messageId.equals(turn.messageId()) && turn.paginationJson() != null) {
                    return Optional.of(ref(turn));
                }
            }
            return Optional.empty();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean updateTurnPagination(CallerScope scope, String conversationId, String messageId,
            int expectedPaginationVersion, int rowCount, boolean previewTruncated, String paginationJson,
            @Nullable String answer) {
        lock.lock();
        try {
            Chat chat = chats.get(key(scope, conversationId));
            if (chat == null) {
                return false;
            }
            for (int i = 0; i < chat.messages.size(); i++) {
                StoredTurn turn = chat.messages.get(i);
                if (messageId.equals(turn.messageId())) {
                    if (turn.paginationVersion() != expectedPaginationVersion) {
                        return false;
                    }
                    chat.messages.set(i, new StoredTurn(turn.messageId(), turn.question(), turn.outcome(), turn.sql(),
                            turn.explanation(), answer != null ? answer : turn.answer(), turn.errorCode(),
                            turn.errorMessage(), rowCount, previewTruncated, turn.previewJson(), turn.createdAt(),
                            turn.continuation(), paginationJson, turn.cursorId(), turn.paginationVersion() + 1));
                    return true;
                }
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    private static PaginatedTurnRef ref(StoredTurn turn) {
        return new PaginatedTurnRef(turn.messageId(), turn.rowCount(), turn.previewTruncated(), turn.paginationJson(),
                turn.paginationVersion());
    }

    @Override
    public List<DeletedChat> expired(Instant cutoff, int limit) {
        lock.lock();
        try {
            List<Map.Entry<String, Chat>> due = new ArrayList<>();
            for (Map.Entry<String, Chat> entry : chats.entrySet()) {
                if (entry.getValue().updatedAt.isBefore(cutoff)) {
                    due.add(entry);
                }
            }
            due.sort(Comparator.comparing(entry -> entry.getValue().updatedAt));
            List<DeletedChat> page = new ArrayList<>();
            for (Map.Entry<String, Chat> entry : due) {
                if (page.size() >= limit) {
                    break;
                }
                page.add(new DeletedChat(scopeOf(entry.getKey()), conversationId(entry.getKey())));
            }
            return List.copyOf(page);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean replaceGeneratedTitle(CallerScope scope, String conversationId, String title) {
        lock.lock();
        try {
            Chat chat = chats.get(key(scope, conversationId));
            if (chat == null || chat.titleUserSet) {
                return false;
            }
            chat.title = trimTitle(title);
            return true;
        } finally {
            lock.unlock();
        }
    }

    private Chat require(CallerScope scope, String conversationId) {
        Chat chat = chats.get(key(scope, conversationId));
        if (chat == null) {
            throw new ChatHistoryException(Kind.NOT_FOUND, "Chat not found");
        }
        return chat;
    }

    private static StoredTurn copy(StoredTurn turn, Instant createdAt) {
        String id = turn.messageId() == null || turn.messageId().isBlank() ? UUID.randomUUID().toString()
                : turn.messageId();
        return new StoredTurn(id, turn.question(), turn.outcome(), turn.sql(), turn.explanation(), turn.answer(),
                turn.errorCode(), turn.errorMessage(), turn.rowCount(), turn.previewTruncated(), turn.previewJson(),
                createdAt, turn.continuation(), turn.paginationJson(), turn.cursorId(), 0);
    }

    private static String trimTitle(String question) {
        String trimmed = question == null ? "" : question.trim().replaceAll("\\s+", " ");
        if (trimmed.length() > 80) {
            return trimmed.substring(0, 80);
        }
        return trimmed.isEmpty() ? "New chat" : trimmed;
    }

    private static boolean before(StoredTurn left, StoredTurn right) {
        int byTime = left.createdAt().compareTo(right.createdAt());
        if (byTime != 0) {
            return byTime < 0;
        }
        return left.messageId().compareTo(right.messageId()) < 0;
    }

    private static int indexOf(List<StoredTurn> turns, String messageId) {
        for (int i = 0; i < turns.size(); i++) {
            if (turns.get(i).messageId().equals(messageId)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean after(ChatSummary row, Cursor mark) {
        int pin = Boolean.compare(row.pinned(), mark.pinned());
        if (pin != 0) {
            return pin < 0;
        }
        int time = row.updatedAt().compareTo(mark.updatedAt());
        if (time != 0) {
            return time < 0;
        }
        return row.conversationId().compareTo(mark.conversationId()) < 0;
    }

    private static ChatSummary summary(String conversationId, Chat chat) {
        return new ChatSummary(conversationId, chat.title, chat.pinned, chat.createdAt, chat.updatedAt);
    }

    private static ChatHeader header(String conversationId, Chat chat) {
        return new ChatHeader(conversationId, chat.title, chat.pinned, chat.contextClearedAt, chat.createdAt,
                chat.updatedAt);
    }

    static String tenant(CallerScope scope) {
        return scope.tenantId() == null ? "" : scope.tenantId();
    }

    private static String key(CallerScope scope, String conversationId) {
        return tenant(scope) + "\0" + scope.actorId() + "\0" + conversationId;
    }

    private static String prefix(CallerScope scope) {
        return tenant(scope) + "\0" + scope.actorId() + "\0";
    }

    private static String conversationId(String key) {
        int second = key.indexOf('\0', key.indexOf('\0') + 1);
        return key.substring(second + 1);
    }

    private static CallerScope scopeOf(String key) {
        int first = key.indexOf('\0');
        int second = key.indexOf('\0', first + 1);
        String tenant = key.substring(0, first);
        String actor = key.substring(first + 1, second);
        return new CallerScope(actor, tenant.isEmpty() ? null : tenant);
    }

    private static final Comparator<ChatSummary> LIST_ORDER = (left, right) -> {
        int pin = Boolean.compare(right.pinned(), left.pinned());
        if (pin != 0) {
            return pin;
        }
        int time = right.updatedAt().compareTo(left.updatedAt());
        if (time != 0) {
            return time;
        }
        return right.conversationId().compareTo(left.conversationId());
    };

    private static final Comparator<StoredTurn> TURN_ORDER = (left, right) -> {
        int time = left.createdAt().compareTo(right.createdAt());
        if (time != 0) {
            return time;
        }
        return left.messageId().compareTo(right.messageId());
    };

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

    private static final class Chat {
        private String title;
        private boolean pinned;
        private boolean titleUserSet;
        private @Nullable Instant contextClearedAt;
        private Instant createdAt;
        private Instant updatedAt;
        private final List<StoredTurn> messages = new ArrayList<>();
    }
}
