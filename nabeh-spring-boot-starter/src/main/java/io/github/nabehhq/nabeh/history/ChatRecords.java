package io.github.nabehhq.nabeh.history;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;

public final class ChatRecords {

    private ChatRecords() {
    }

    public record StoredTurn(String messageId, String question, String outcome, @Nullable String sql,
            @Nullable String explanation, @Nullable String answer, @Nullable String errorCode,
            @Nullable String errorMessage, @Nullable Integer rowCount, boolean previewTruncated,
            @Nullable String previewJson, Instant createdAt, boolean continuation, @Nullable String paginationJson,
            @Nullable String cursorId, int paginationVersion) {

        public StoredTurn(String messageId, String question, String outcome, @Nullable String sql,
                @Nullable String explanation, @Nullable String answer, @Nullable String errorCode,
                @Nullable String errorMessage, @Nullable Integer rowCount, boolean previewTruncated,
                @Nullable String previewJson, Instant createdAt) {
            this(messageId, question, outcome, sql, explanation, answer, errorCode, errorMessage, rowCount,
                    previewTruncated, previewJson, createdAt, false, null, null, 0);
        }
    }

    public record ChatSummary(String conversationId, String title, boolean pinned, Instant createdAt,
            Instant updatedAt) {
    }

    public record ChatList(List<ChatSummary> chats, @Nullable String nextCursor) {
    }

    public record ChatHeader(String conversationId, String title, boolean pinned, @Nullable Instant contextClearedAt,
            Instant createdAt, Instant updatedAt) {
    }

    public record Transcript(ChatHeader chat, List<StoredTurn> messages, @Nullable String olderMessageId) {
    }
}
