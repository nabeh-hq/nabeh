package io.github.nabehhq.nabeh.core.continuation;

import org.jspecify.annotations.Nullable;

/**
 * Result of classifying whether a user message is a pure pagination/continuation command.
 *
 * @param action
 *            classified action, or {@link ContinuationAction#NONE} when the question must route to the LLM planner
 * @param requestedCount
 *            requested row batch size for {@link ContinuationAction#NEXT_N} (may hold {@code <= 0} if caller entered an
 *            invalid count)
 * @param targetPage
 *            1-based target page for {@link ContinuationAction#GOTO_PAGE} (may hold {@code <= 0} if caller entered an
 *            invalid page number)
 * @param detectedLanguage
 *            {@code "ar"}, {@code "en"}, or {@code null} for symbol-only commands ({@code "..."}, {@code ">>"}, etc.)
 * @param matchedPhrase
 *            normalized matched command text, if any
 */
public record ContinuationIntent(ContinuationAction action, @Nullable Integer requestedCount,
        @Nullable Integer targetPage, @Nullable String detectedLanguage, @Nullable String matchedPhrase) {

    public static final ContinuationIntent NONE = new ContinuationIntent(ContinuationAction.NONE, null, null, null,
            null);

    public boolean isContinuation() {
        return action != ContinuationAction.NONE;
    }
}
