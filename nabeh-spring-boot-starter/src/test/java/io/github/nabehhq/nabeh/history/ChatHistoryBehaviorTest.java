package io.github.nabehhq.nabeh.history;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.nabehhq.nabeh.api.CallerScope;
import io.github.nabehhq.nabeh.api.UnauthenticatedException;
import io.github.nabehhq.nabeh.core.memory.ConversationTurn;
import io.github.nabehhq.nabeh.core.memory.NabehConversationMemory;
import io.github.nabehhq.nabeh.history.ChatHistoryException.Kind;
import io.github.nabehhq.nabeh.history.ChatRecords.ChatSummary;
import io.github.nabehhq.nabeh.history.ChatRecords.StoredTurn;
import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatHistoryBehaviorTest {

    private static final CallerScope ADA = new CallerScope("ada", "acme");

    @Test
    void beginDropsAFailureLeftOnTheThread() {
        ChatHistorySignals.set("failed");
        ChatHistorySignals.begin();
        assertThat(ChatHistorySignals.consume()).isNull();
        ChatHistorySignals.set("stored");
        assertThat(ChatHistorySignals.consume()).isEqualTo("stored");
    }

    @Test
    void anonymousChatRoutesRejectTheCaller() {
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore();
        NabehChatHistory history = new NabehChatHistory(store, new NabehProperties(), null, null, null);
        try {
            ChatHistoryController controller = new ChatHistoryController(history, request -> CallerScope.ANONYMOUS,
                    new NabehProperties());
            assertThat(controller.capabilities()).containsEntry("enabled", true);
            assertThatThrownBy(() -> controller.list(30, null, null, new MockHttpServletRequest()))
                    .isInstanceOf(UnauthenticatedException.class);
        } finally {
            history.close();
        }
    }

    @Test
    void missingChatDoesNotClearMemoryAndAFailedClearIsRetryable() {
        Instant start = Instant.parse("2026-11-08T00:00:00Z");
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore(Clock.fixed(start, ZoneOffset.UTC));
        RecordingMemory memory = new RecordingMemory();
        NabehChatHistory history = history(store, memory);
        try {
            assertThatThrownBy(() -> history.continueChat(ADA, "missing", false))
                    .isInstanceOf(ChatHistoryException.class).extracting(ex -> ((ChatHistoryException) ex).kind())
                    .isEqualTo(Kind.NOT_FOUND);
            assertThat(memory.cleared).isEmpty();

            store.append(ADA, "conv", start, turn("one", "SUCCESS", "SELECT 1", start));
            memory.failClear = true;
            assertThatThrownBy(() -> history.continueChat(ADA, "conv", false)).isInstanceOf(ChatHistoryException.class)
                    .extracting(ex -> ((ChatHistoryException) ex).kind()).isEqualTo(Kind.MEMORY_CLEAR_FAILED);
            assertThat(memory.added).isEmpty();

            memory.failClear = false;
            history.continueChat(ADA, "conv", false);
            assertThat(memory.added).containsExactly("one");
        } finally {
            history.close();
        }
    }

    @Test
    void restoreSeedsTurnsFromBeforeTheClear() {
        Instant start = Instant.parse("2026-11-08T00:00:00Z");
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore(
                Clock.fixed(start.plusSeconds(10), ZoneOffset.UTC));
        store.append(ADA, "conv", start, turn("before", "SUCCESS", "SELECT 1", start));
        assertThat(store.markContextCleared(ADA, "conv")).isTrue();
        Instant after = start.plusSeconds(11);
        store.append(ADA, "conv", after, turn("after", "SUCCESS", "SELECT 2", after));
        RecordingMemory memory = new RecordingMemory();
        NabehChatHistory history = history(store, memory);
        try {
            history.continueChat(ADA, "conv", true);
            assertThat(memory.added).containsExactly("before", "after");
        } finally {
            history.close();
        }
    }

    @Test
    void sweepClearsMemoryForEachDeletedChatAndStopsAtTheBatch() {
        Instant old = Instant.parse("2020-01-01T00:00:00Z");
        InMemoryChatHistoryStore store = new InMemoryChatHistoryStore(Clock.fixed(old.plusSeconds(10), ZoneOffset.UTC));
        store.append(ADA, "a", old, turn("a", "SUCCESS", "SELECT 1", old));
        store.append(ADA, "b", old, turn("b", "SUCCESS", "SELECT 2", old.plusSeconds(1)));
        store.append(ADA, "c", old, turn("c", "SUCCESS", "SELECT 3", old.plusSeconds(2)));
        assertThat(store.expired(old.plusSeconds(3), 2)).extracting(chat -> chat.conversationId()).containsExactly("a",
                "b");
        assertThat(store.list(ADA, 10, null, null).chats()).hasSize(3);

        RecordingMemory memory = new RecordingMemory();
        NabehChatHistory history = history(store, memory);
        try {
            assertThat(history.sweep(old.plusSeconds(3), 1)).isEqualTo(1);
            assertThat(memory.cleared).hasSize(1);
            assertThat(store.list(ADA, 10, null, null).chats()).extracting(ChatSummary::conversationId)
                    .containsExactly("c", "b");
        } finally {
            history.close();
        }
    }

    private static NabehChatHistory history(ChatHistoryStore store, RecordingMemory memory) {
        return new NabehChatHistory(store, new NabehProperties(), memory, null, null);
    }

    private static StoredTurn turn(String question, String outcome, String sql, Instant createdAt) {
        return new StoredTurn(null, question, outcome, sql, null, null, null, null, 1, false, null, createdAt);
    }

    private static final class RecordingMemory implements NabehConversationMemory {
        private final List<String> cleared = new ArrayList<>();
        private final List<String> added = new ArrayList<>();
        private boolean failClear;

        @Override
        public List<ConversationTurn> getHistory(String conversationId) {
            return List.of();
        }

        @Override
        public void addTurn(String conversationId, ConversationTurn turn) {
            added.add(turn.question());
        }

        @Override
        public void clear(String conversationId) {
            if (failClear) {
                throw new IllegalStateException("clear failed");
            }
            cleared.add(conversationId);
        }

        @Override
        public long conversationCount() {
            return 0;
        }
    }
}
