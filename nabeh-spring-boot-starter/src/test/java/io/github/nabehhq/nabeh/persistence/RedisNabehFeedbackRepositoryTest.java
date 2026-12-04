package io.github.nabehhq.nabeh.persistence;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.github.nabehhq.nabeh.core.feedback.FeedbackEntry;
import io.github.nabehhq.nabeh.core.feedback.FeedbackRating;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Exercises the repository against a list-backed stand-in for Redis list semantics (LPUSH, LTRIM, LRANGE, LLEN).
 */
class RedisNabehFeedbackRepositoryTest {

    private final List<String> list = new ArrayList<>();
    private StringRedisTemplate redis;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ListOperations<String, String> ops = mock(ListOperations.class);
        redis = mock(StringRedisTemplate.class);
        when(redis.opsForList()).thenReturn(ops);
        when(ops.leftPush(eq(RedisNabehFeedbackRepository.KEY), ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> {
                    list.add(0, invocation.getArgument(1));
                    return (long) list.size();
                });
        Mockito.doAnswer(invocation -> {
            long start = invocation.getArgument(1);
            long end = invocation.getArgument(2);
            int to = (int) Math.min(end + 1, list.size());
            while (list.size() > to) {
                list.remove(list.size() - 1);
            }
            for (long i = 0; i < start && !list.isEmpty(); i++) {
                list.remove(0);
            }
            return null;
        }).when(ops).trim(eq(RedisNabehFeedbackRepository.KEY), anyLong(), anyLong());
        when(ops.range(eq(RedisNabehFeedbackRepository.KEY), anyLong(), anyLong())).thenAnswer(invocation -> {
            long end = invocation.getArgument(2);
            int to = end < 0 ? list.size() : (int) Math.min(end + 1, list.size());
            return new ArrayList<>(list.subList(0, to));
        });
        when(ops.size(RedisNabehFeedbackRepository.KEY)).thenAnswer(invocation -> (long) list.size());
    }

    @Test
    void roundTripsAllFieldsLatestFirst() {
        RedisNabehFeedbackRepository repository = repository(10);
        repository.save(
                new FeedbackEntry("id-1", "c1", "actor-1", "Q1", "SELECT 1", FeedbackRating.POSITIVE, "good", 100L));
        repository.save(new FeedbackEntry("id-2", null, null, "Q2", "SELECT 2", FeedbackRating.NEGATIVE, null, 200L));

        assertThat(repository.findAll(10)).containsExactly(
                new FeedbackEntry("id-2", null, null, "Q2", "SELECT 2", FeedbackRating.NEGATIVE, null, 200L),
                new FeedbackEntry("id-1", "c1", "actor-1", "Q1", "SELECT 1", FeedbackRating.POSITIVE, "good", 100L));
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    void trimsToMaxEntries() {
        RedisNabehFeedbackRepository repository = repository(2);
        repository.save(new FeedbackEntry("Q1", "SELECT 1", FeedbackRating.POSITIVE, null));
        repository.save(new FeedbackEntry("Q2", "SELECT 2", FeedbackRating.POSITIVE, null));
        repository.save(new FeedbackEntry("Q3", "SELECT 3", FeedbackRating.POSITIVE, null));

        assertThat(repository.count()).isEqualTo(2);
        assertThat(repository.findAll(10)).extracting(FeedbackEntry::question).containsExactly("Q3", "Q2");
    }

    @Test
    void findPositiveSkipsNegativeAndHonoursLimit() {
        RedisNabehFeedbackRepository repository = repository(10);
        repository.save(new FeedbackEntry("Q1", "SELECT 1", FeedbackRating.POSITIVE, null));
        repository.save(new FeedbackEntry("Q2", "SELECT 2", FeedbackRating.NEGATIVE, null));
        repository.save(new FeedbackEntry("Q3", "SELECT 3", FeedbackRating.POSITIVE, null));

        assertThat(repository.findPositive(10)).extracting(FeedbackEntry::question).containsExactly("Q3", "Q1");
        assertThat(repository.findPositive(1)).extracting(FeedbackEntry::question).containsExactly("Q3");
        assertThat(repository.findPositive(0)).isEmpty();
    }

    @Test
    void skipsUnreadableEntries() {
        RedisNabehFeedbackRepository repository = repository(10);
        repository.save(new FeedbackEntry("Q1", "SELECT 1", FeedbackRating.POSITIVE, null));
        list.add(0, "not json");

        assertThat(repository.findAll(10)).extracting(FeedbackEntry::question).containsExactly("Q1");
    }

    @Test
    void rejectsNonPositiveMaxEntries() {
        assertThatThrownBy(() -> repository(0)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-entries");
    }

    private RedisNabehFeedbackRepository repository(int maxEntries) {
        return new RedisNabehFeedbackRepository(redis, JsonMapper.builder().build(), maxEntries);
    }
}
