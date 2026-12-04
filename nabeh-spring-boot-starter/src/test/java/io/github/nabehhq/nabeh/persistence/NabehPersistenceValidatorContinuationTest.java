package io.github.nabehhq.nabeh.persistence;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorStore;
import io.github.nabehhq.nabeh.properties.NabehProperties;
import io.github.nabehhq.nabeh.properties.NabehStoreType;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NabehPersistenceValidatorContinuationTest {

    @Test
    void validatesSupportedAndUnsupportedContinuationStoreValues() {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.refresh();
        try {
            for (String store : new String[] { "auto", "memory", "jdbc", "redis" }) {
                NabehProperties props = baseMemoryProps();
                props.getContinuation().setStore(store);
                assertThatCode(() -> new NabehPersistenceValidator(ctx, props).afterSingletonsInstantiated())
                        .doesNotThrowAnyException();
            }

            NabehProperties invalid = baseMemoryProps();
            invalid.getContinuation().setStore("invalid");
            assertThatThrownBy(() -> new NabehPersistenceValidator(ctx, invalid).afterSingletonsInstantiated())
                    .isInstanceOf(NabehStoreConfigurationException.class)
                    .hasMessageContaining("Unsupported nabeh.continuation.store");

            // Disabled continuation skips validation even with unrecognized store string
            invalid.getContinuation().setEnabled(false);
            assertThatCode(() -> new NabehPersistenceValidator(ctx, invalid).afterSingletonsInstantiated())
                    .doesNotThrowAnyException();
        } finally {
            ctx.close();
        }
    }

    @Test
    void rejectsCustomPaginationCursorStoreWhenExplicitJdbcOrRedisConfigured() {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.registerBean("customCursorStore", PaginationCursorStore.class, NoopCustomCursorStore::new);
        ctx.refresh();
        try {
            NabehProperties auto = baseMemoryProps();
            auto.getContinuation().setStore("auto");
            assertThatCode(() -> new NabehPersistenceValidator(ctx, auto).afterSingletonsInstantiated())
                    .doesNotThrowAnyException();

            NabehProperties jdbc = baseMemoryProps();
            jdbc.getContinuation().setStore("jdbc");
            assertThatThrownBy(() -> new NabehPersistenceValidator(ctx, jdbc).afterSingletonsInstantiated())
                    .isInstanceOf(NabehStoreConfigurationException.class).hasMessageContaining("customCursorStore");

            NabehProperties redis = baseMemoryProps();
            redis.getContinuation().setStore("redis");
            assertThatThrownBy(() -> new NabehPersistenceValidator(ctx, redis).afterSingletonsInstantiated())
                    .isInstanceOf(NabehStoreConfigurationException.class).hasMessageContaining("customCursorStore");
        } finally {
            ctx.close();
        }
    }

    private static NabehProperties baseMemoryProps() {
        NabehProperties props = new NabehProperties();
        props.getMemory().setStore(NabehStoreType.MEMORY);
        props.getFeedback().setStore(NabehStoreType.MEMORY);
        props.getSchemaLinking().setStore(NabehStoreType.MEMORY);
        props.getCache().setStore(NabehStoreType.MEMORY);
        return props;
    }

    private static final class NoopCustomCursorStore implements PaginationCursorStore {

        @Override
        public void save(PaginationCursorRecord record, boolean markActive) {
        }

        @Override
        public Optional<PaginationCursorRecord> findActive(String scopeKey, String conversationId) {
            return Optional.empty();
        }

        @Override
        public Optional<PaginationCursorRecord> findById(String scopeKey, String cursorId) {
            return Optional.empty();
        }

        @Override
        public Optional<PaginationCursorRecord> advanceAndGet(String scopeKey, String cursorId, int newOffset,
                int returnedCount, int pageSize, Long totalRowCount, boolean hasMore, boolean updateActivePosition,
                long newExpiresAtMillis) {
            return Optional.empty();
        }

        @Override
        public void syncServedRows(String scopeKey, String cursorId, int offset, int servedCount) {
        }

        @Override
        public void clearConversation(String scopeKey, String conversationId) {
        }

        @Override
        public int deleteExpired(long nowEpochMillis, int batchLimit) {
            return 0;
        }
    }
}
