package io.github.nabehhq.nabeh.core.feedback;

import java.util.List;

/**
 * Repository interface for capturing, querying, and exporting query feedback.
 */
public interface NabehFeedbackRepository {

    /**
     * Store feedback entry.
     *
     * @param entry
     *            the feedback entry to store
     */
    void save(FeedbackEntry entry);

    /**
     * Retrieve recent feedback entries with default limit (100).
     *
     * @return list of entries, latest first
     */
    default List<FeedbackEntry> findAll() {
        return findAll(100);
    }

    /**
     * Retrieve recent feedback entries.
     *
     * @param limit
     *            maximum entries to return
     *
     * @return list of entries, latest first
     */
    List<FeedbackEntry> findAll(int limit);

    /**
     * Retrieve recent positive feedback entries suitable for promotion into verified queries.
     *
     * @param limit
     *            maximum entries to return
     *
     * @return list of positive entries, latest first
     */
    List<FeedbackEntry> findPositive(int limit);

    /**
     * Total number of stored feedback entries.
     *
     * @return total count
     */
    long count();
}
