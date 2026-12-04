package io.github.nabehhq.nabeh.core.memory;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe, bounded, in-memory conversation memory with TTL expiry.
 */
public class InMemoryNabehConversationMemory implements NabehConversationMemory {

    private final int maxTurnsPerConversation;
    private final int maxConversations;
    private final Duration expireAfter;
    private final Clock clock;
    private final ReentrantLock lock;
    private final LinkedHashMap<String, ConversationState> conversations;

    private static class ConversationState {
        private final List<ConversationTurn> turns = new ArrayList<>();
        private long lastAccessedMillis;

        ConversationState(long now) {
            this.lastAccessedMillis = now;
        }
    }

    public InMemoryNabehConversationMemory(int maxTurnsPerConversation, Duration expireAfter) {
        this(maxTurnsPerConversation, 500, expireAfter, Clock.systemUTC());
    }

    public InMemoryNabehConversationMemory(int maxTurnsPerConversation, int maxConversations, Duration expireAfter,
            Clock clock) {
        if (maxTurnsPerConversation <= 0) {
            throw new IllegalArgumentException("maxTurnsPerConversation must be positive: " + maxTurnsPerConversation);
        }
        if (maxConversations <= 0) {
            throw new IllegalArgumentException("maxConversations must be positive: " + maxConversations);
        }
        this.maxTurnsPerConversation = maxTurnsPerConversation;
        this.maxConversations = maxConversations;
        this.expireAfter = Objects.requireNonNull(expireAfter, "expireAfter must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.lock = new ReentrantLock();
        this.conversations = new LinkedHashMap<>(maxConversations, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, ConversationState> eldest) {
                return size() > InMemoryNabehConversationMemory.this.maxConversations;
            }
        };
    }

    @Override
    public List<ConversationTurn> getHistory(String conversationId) {
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        lock.lock();
        try {
            long now = clock.millis();
            ConversationState state = conversations.get(conversationId);
            if (state == null) {
                return List.of();
            }
            if (now - state.lastAccessedMillis >= expireAfter.toMillis()) {
                conversations.remove(conversationId);
                return List.of();
            }
            state.lastAccessedMillis = now;
            return Collections.unmodifiableList(new ArrayList<>(state.turns));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void addTurn(String conversationId, ConversationTurn turn) {
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        Objects.requireNonNull(turn, "turn must not be null");
        lock.lock();
        try {
            long now = clock.millis();
            ConversationState state = conversations.computeIfAbsent(conversationId, k -> new ConversationState(now));
            state.lastAccessedMillis = now;
            state.turns.add(turn);
            while (state.turns.size() > maxTurnsPerConversation) {
                state.turns.remove(0);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void clear(String conversationId) {
        Objects.requireNonNull(conversationId, "conversationId must not be null");
        lock.lock();
        try {
            conversations.remove(conversationId);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long conversationCount() {
        lock.lock();
        try {
            long now = clock.millis();
            conversations.entrySet().removeIf(e -> now - e.getValue().lastAccessedMillis >= expireAfter.toMillis());
            return conversations.size();
        } finally {
            lock.unlock();
        }
    }
}
