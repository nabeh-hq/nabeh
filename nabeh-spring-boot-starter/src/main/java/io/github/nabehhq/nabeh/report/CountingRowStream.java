package io.github.nabehhq.nabeh.report;

import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.core.executor.RowStream;

/**
 * Counts rows actually consumed by a renderer. The count is the authoritative {@code rowCount} persisted on the READY
 * record; it is never derived from progress callbacks, which only run every couple of seconds.
 */
final class CountingRowStream implements RowStream {

    private final RowStream delegate;
    private final AtomicLong counter;

    CountingRowStream(RowStream delegate, AtomicLong counter) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.counter = Objects.requireNonNull(counter, "counter must not be null");
    }

    @Override
    public boolean next() throws SQLException {
        boolean hasRow = delegate.next();
        if (hasRow) {
            counter.incrementAndGet();
        }
        return hasRow;
    }

    @Override
    public int columnCount() throws SQLException {
        return delegate.columnCount();
    }

    @Override
    public String columnLabel(int index) throws SQLException {
        return delegate.columnLabel(index);
    }

    @Override
    public String columnTypeName(int index) throws SQLException {
        return delegate.columnTypeName(index);
    }

    @Override
    public @Nullable Object getObject(int index) throws SQLException {
        return delegate.getObject(index);
    }

    @Override
    public void close() throws SQLException {
        delegate.close();
    }
}
