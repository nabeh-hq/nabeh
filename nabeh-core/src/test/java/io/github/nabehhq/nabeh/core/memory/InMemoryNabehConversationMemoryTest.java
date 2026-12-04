package io.github.nabehhq.nabeh.core.memory;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryNabehConversationMemoryTest {

    @Test
    void recordsAndRetrievesHistoryInOrder() {
        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));

        memory.addTurn("c1", new ConversationTurn("Q1", "SELECT 1", null, "A1"));
        memory.addTurn("c1", new ConversationTurn("Q2", "SELECT 2", null, "A2"));

        List<ConversationTurn> history = memory.getHistory("c1");
        assertThat(history).hasSize(2);
        assertThat(history.get(0).question()).isEqualTo("Q1");
        assertThat(history.get(1).question()).isEqualTo("Q2");
    }

    @Test
    void enforcesMaxTurnsPerConversation() {
        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(2, Duration.ofMinutes(30));

        memory.addTurn("c1", new ConversationTurn("Q1", "SELECT 1", null, null));
        memory.addTurn("c1", new ConversationTurn("Q2", "SELECT 2", null, null));
        memory.addTurn("c1", new ConversationTurn("Q3", "SELECT 3", null, null));

        List<ConversationTurn> history = memory.getHistory("c1");
        assertThat(history).hasSize(2);
        // Oldest Q1 must have been evicted, retaining Q2 and Q3
        assertThat(history.get(0).question()).isEqualTo("Q2");
        assertThat(history.get(1).question()).isEqualTo("Q3");
    }

    @Test
    void clearRemovesHistoryForConversation() {
        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMinutes(30));
        memory.addTurn("c1", new ConversationTurn("Q1", "SELECT 1", null, null));

        memory.clear("c1");

        assertThat(memory.getHistory("c1")).isEmpty();
    }

    @Test
    void expiredConversationsAreCleanedUp() throws InterruptedException {
        InMemoryNabehConversationMemory memory = new InMemoryNabehConversationMemory(5, Duration.ofMillis(50));
        memory.addTurn("c1", new ConversationTurn("Q1", "SELECT 1", null, null));

        Thread.sleep(70);

        assertThat(memory.getHistory("c1")).isEmpty();
    }
}
