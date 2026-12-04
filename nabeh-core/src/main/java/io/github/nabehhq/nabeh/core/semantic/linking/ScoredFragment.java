package io.github.nabehhq.nabeh.core.semantic.linking;

import java.util.Objects;

/**
 * A retrieved fragment identifier and its similarity score.
 */
public record ScoredFragment(String id, double score) {
    public ScoredFragment {
        Objects.requireNonNull(id, "id must not be null");
    }
}
