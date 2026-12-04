package io.github.nabehhq.nabeh.history;

import org.jspecify.annotations.Nullable;

/**
 * The ask thread's history outcome, read once by the HTTP layer for {@code X-Nabeh-Chat-History}.
 */
public final class ChatHistorySignals {

    public static final String HEADER = "X-Nabeh-Chat-History";

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private ChatHistorySignals() {
    }

    /** Drops a value left by an earlier ask on this thread. */
    public static void begin() {
        CURRENT.remove();
    }

    public static void set(String value) {
        CURRENT.set(value);
    }

    public static @Nullable String consume() {
        String value = CURRENT.get();
        CURRENT.remove();
        return value;
    }
}
