package io.github.nabehhq.nabeh.savedquery;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.SavedQuery;

/**
 * Wire DTOs for the saved-query API (§7). Tenant and actor stay internal: an item exposes {@code mine} instead of
 * {@code actorId} so the UI can hide creator-only actions without an identity endpoint, while {@code lastRunBy} remains
 * visible so another user sees who ran it without a link that would 404.
 */
public final class SavedQueryDtos {

    private SavedQueryDtos() {
    }

    public record SaveRequest(@Nullable String name, @Nullable String sql, @Nullable Boolean stripTrailingLimit) {
    }

    public record PatchRequest(@Nullable String name, @Nullable String sql, @Nullable String format,
            @Nullable Boolean stripTrailingLimit) {
    }

    public record RunRequest(@Nullable String format, @Nullable String timezone) {
    }

    public record CapabilitiesResponse(boolean enabled, boolean canSave, boolean canRun, boolean anonymous,
            String scope, List<String> formats, boolean scheduling, int reportTtlDays) {
        public static CapabilitiesResponse from(SavedQueryService.Capabilities capabilities) {
            return new CapabilitiesResponse(capabilities.enabled(), capabilities.canSave(), capabilities.canRun(),
                    capabilities.anonymous(), capabilities.scope(), capabilities.formats(), capabilities.scheduling(),
                    capabilities.reportTtlDays());
        }
    }

    /**
     * One favorite as stored (Appendix A): the guard-sanitised SQL, the run bookkeeping, and the caller-relative flags.
     * {@code sql} is {@code null} with {@code sqlRedacted=true} when the statement now violates column policy and the
     * caller is not the creator (§10). {@code createdBy} feeds the drawer's "created by" label (the {@code q} filter
     * searches the creator too), and {@code runnerIsCaller} lets the UI say "last run" instead of "last run by …"
     * without an identity endpoint (§9.2).
     */
    public record Item(String savedQueryId, String name, @Nullable String sql, String format, Instant createdAt,
            Instant updatedAt, @Nullable Instant lastUsedAt, @Nullable Instant lastRunAt, @Nullable String lastReportId,
            @Nullable String lastRunBy, @Nullable String lastRunStatus, @Nullable String lastErrorCode,
            @Nullable String lastErrorMessage, boolean sqlRedacted, boolean mine, String createdBy,
            boolean runnerIsCaller, int scheduleCount) {
        public static Item from(SavedQuery query, boolean mine, boolean runnerIsCaller, int scheduleCount) {
            return new Item(query.savedQueryId(), query.name(), query.sql(), query.format().id(), query.createdAt(),
                    query.updatedAt(), query.lastUsedAt(), query.lastRunAt(), query.lastReportId(), query.lastRunBy(),
                    query.lastRunStatus() == null ? null : query.lastRunStatus().name(), query.lastErrorCode(),
                    query.lastErrorMessage(), query.sqlRedacted(), mine, query.actorId(), runnerIsCaller,
                    scheduleCount);
        }
    }

    public record ListResponse(List<Item> items, @Nullable String nextCursor, int page, int size, int total,
            int totalPages, List<String> creators, int attentionCount) {
        public ListResponse(List<Item> items, @Nullable String nextCursor) {
            this(items, nextCursor, 0, items.size(), items.size(), items.isEmpty() ? 0 : 1, List.of(), 0);
        }
    }
}
