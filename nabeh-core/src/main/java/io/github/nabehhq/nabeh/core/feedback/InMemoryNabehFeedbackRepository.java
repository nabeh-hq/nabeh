package io.github.nabehhq.nabeh.core.feedback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe, bounded, in-memory feedback repository.
 */
public class InMemoryNabehFeedbackRepository implements NabehFeedbackRepository {

    private final int maxEntries;
    private final List<FeedbackEntry> entries;
    private final ReentrantLock lock;

    public InMemoryNabehFeedbackRepository(int maxEntries) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be positive: " + maxEntries);
        }
        this.maxEntries = maxEntries;
        this.entries = new ArrayList<>(maxEntries);
        this.lock = new ReentrantLock();
    }

    @Override
    public void save(FeedbackEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        lock.lock();
        try {
            entries.add(entry);
            while (entries.size() > maxEntries) {
                entries.remove(0);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<FeedbackEntry> findAll(int limit) {
        int effectiveLimit = Math.max(limit, 0);
        lock.lock();
        try {
            List<FeedbackEntry> copy = new ArrayList<>(entries);
            Collections.reverse(copy);
            if (copy.size() > effectiveLimit) {
                return copy.subList(0, effectiveLimit);
            }
            return copy;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<FeedbackEntry> findPositive(int limit) {
        int effectiveLimit = Math.max(limit, 0);
        lock.lock();
        try {
            List<FeedbackEntry> copy = new ArrayList<>();
            for (int i = entries.size() - 1; i >= 0 && copy.size() < effectiveLimit; i--) {
                FeedbackEntry e = entries.get(i);
                if (e.rating() == FeedbackRating.POSITIVE) {
                    copy.add(e);
                }
            }
            return copy;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long count() {
        lock.lock();
        try {
            return entries.size();
        } finally {
            lock.unlock();
        }
    }
}
