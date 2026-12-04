package io.github.nabehhq.nabeh.core.memory;

import java.util.List;

/**
 * Thread-safe interface for managing multi-turn conversation memory.
 */
public interface NabehConversationMemory {

    /**
     * Retrieve ordered history of previous turns for the given conversation ID.
     *
     * @param conversationId
     *            the conversation identifier
     *
     * @return unmodifiable list of previous turns, ordered chronologically
     */
    List<ConversationTurn> getHistory(String conversationId);

    /**
     * Append a turn to the conversation history.
     *
     * @param conversationId
     *            the conversation identifier
     * @param turn
     *            the turn to append
     */
    void addTurn(String conversationId, ConversationTurn turn);

    /**
     * Clear all turns for the given conversation ID.
     *
     * @param conversationId
     *            the conversation identifier
     */
    void clear(String conversationId);

    /**
     * Total number of tracked active conversations.
     *
     * @return count of active conversations
     */
    long conversationCount();
}
