package io.github.nabehhq.nabeh.core.feedback;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class InMemoryNabehFeedbackRepositoryTest {

    @Test
    void savesAndRetrievesFeedbackInOrder() {
        InMemoryNabehFeedbackRepository repository = new InMemoryNabehFeedbackRepository(100);

        repository.save(new FeedbackEntry("1", "c1", "Q1", "SELECT 1", FeedbackRating.POSITIVE, "Great",
                System.currentTimeMillis()));
        repository.save(new FeedbackEntry("2", "c1", "Q2", "SELECT 2", FeedbackRating.NEGATIVE, "Wrong table",
                System.currentTimeMillis()));

        assertThat(repository.count()).isEqualTo(2);

        List<FeedbackEntry> all = repository.findAll(10);
        assertThat(all).hasSize(2);
        // Latest first
        assertThat(all.get(0).id()).isEqualTo("2");
        assertThat(all.get(1).id()).isEqualTo("1");

        List<FeedbackEntry> positive = repository.findPositive(10);
        assertThat(positive).hasSize(1);
        assertThat(positive.get(0).id()).isEqualTo("1");
    }

    @Test
    void boundedCapacityEvictsOldestEntries() {
        InMemoryNabehFeedbackRepository repository = new InMemoryNabehFeedbackRepository(2);

        repository.save(new FeedbackEntry("1", null, "Q1", "SELECT 1", FeedbackRating.POSITIVE, null,
                System.currentTimeMillis()));
        repository.save(new FeedbackEntry("2", null, "Q2", "SELECT 2", FeedbackRating.POSITIVE, null,
                System.currentTimeMillis()));
        repository.save(new FeedbackEntry("3", null, "Q3", "SELECT 3", FeedbackRating.POSITIVE, null,
                System.currentTimeMillis()));

        assertThat(repository.count()).isEqualTo(2);
        List<FeedbackEntry> all = repository.findAll(10);
        assertThat(all).extracting(FeedbackEntry::id).containsExactly("3", "2");
    }
}
