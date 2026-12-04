package io.github.nabehhq.nabeh.api;

import java.util.Map;

/**
 * Thrown when an automated caller exceeds the configured consecutive pagination page budget for a cursor.
 */
public class PaginationBudgetExceededException extends NabehException {

    private final int maxConsecutivePages;

    public PaginationBudgetExceededException(String message, int maxConsecutivePages) {
        super("PAGINATION_BUDGET_EXCEEDED", message, Map.of("maxConsecutivePages", maxConsecutivePages));
        this.maxConsecutivePages = maxConsecutivePages;
    }

    public int getMaxConsecutivePages() {
        return maxConsecutivePages;
    }
}
