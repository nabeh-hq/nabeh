package io.github.nabehhq.nabeh.core.guard;

import org.jspecify.annotations.Nullable;

/**
 * Per-mode guard limits passed to {@code SqlGuard#validate(String, GuardLimits)}.
 * <p>
 * {@code defaultLimit} is {@code null} when the guard must not inject a default {@code LIMIT} (report mode).
 * {@code maxRows} is the finite hard cap enforced by clamping or, under {@link LimitPolicy#REJECT}, rejecting explicit
 * limits above it.
 *
 * @param defaultLimit
 *            the {@code LIMIT} to inject when none is present, or {@code null}
 * @param maxRows
 *            the finite row cap
 * @param limitPolicy
 *            how an explicit limit above {@code maxRows} is handled
 */
public record GuardLimits(@Nullable Integer defaultLimit, int maxRows, LimitPolicy limitPolicy) {

    public GuardLimits {
        limitPolicy = limitPolicy != null ? limitPolicy : LimitPolicy.CLAMP;
    }

    /**
     * Compatibility constructor: the historical clamp behavior.
     */
    public GuardLimits(@Nullable Integer defaultLimit, int maxRows) {
        this(defaultLimit, maxRows, LimitPolicy.CLAMP);
    }
}
