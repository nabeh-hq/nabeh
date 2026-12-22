package io.github.nabehhq.nabeh.pipeline;

import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.BoundaryCode;
import io.github.nabehhq.nabeh.api.PageInfo;
import io.github.nabehhq.nabeh.core.continuation.PaginationCursorRecord;

import static org.assertj.core.api.Assertions.assertThat;

class StoredCursorSnapshotTest {

    @Test
    void withCursorAdvanceEnforcesMonotonicHighWaterAndKeepsDisplayOffsetAndPagePinned() {
        PaginationCursorRecord record = new PaginationCursorRecord("cur-1", "scope-1", "conv-1", "Show orders",
                "SELECT id FROM orders LIMIT 5", "SELECT id FROM orders", "Orders", "en", 5, 5, 5, 25L, true, false,
                false, true, 1, 1_000L, 60_000L);
        PageInfo pageInfo = new PageInfo(5, 5, 2, true, "v1.next", "v1.prev", true, "NEXT_N", "Show orders",
                "SELECT id FROM orders LIMIT 5", false, "v1.rep", false, true, true, 100, null);

        StoredCursorSnapshot snap = StoredCursorSnapshot.from(record, pageInfo);
        assertThat(snap.cursorId()).isEqualTo("cur-1");
        assertThat(snap.displayOffset()).isEqualTo(5);
        assertThat(snap.currentOffset()).isEqualTo(5);
        assertThat(snap.page()).isEqualTo(2);

        // Forward advance updates high-water while keeping displayOffset=5 and page=2 pinned
        StoredCursorSnapshot fwd = snap.withCursorAdvance(10, 5, 25L, true, true, true);
        assertThat(fwd.displayOffset()).isEqualTo(5);
        assertThat(fwd.page()).isEqualTo(2);
        assertThat(fwd.currentOffset()).isEqualTo(10);
        assertThat(fwd.lastReturnedCount()).isEqualTo(5);
        assertThat(fwd.capReached()).isTrue();
        assertThat(fwd.reportRecommended()).isTrue();

        // Backward < Previous preserves high-water frontier, capReached, reportRecommended, and totalRowCount when
        // null,
        // while tracking the monotonic lowest loaded offset.
        StoredCursorSnapshot back = fwd.withCursorAdvance(0, 5, null, true, false, false);
        assertThat(back.displayOffset()).isEqualTo(5);
        assertThat(back.effectiveLoadedStartOffset()).isZero();
        assertThat(back.currentOffset()).isEqualTo(10);
        assertThat(back.lastReturnedCount()).isEqualTo(5);
        assertThat(back.hasMore()).isTrue();
        assertThat(back.capReached()).isTrue();
        assertThat(back.reportRecommended()).isTrue();
        assertThat(back.totalRowCount()).isEqualTo(25L);

        // Legacy snapshot with null loadedStartOffset and null deterministicSummary falls back safely
        StoredCursorSnapshot legacy = new StoredCursorSnapshot("cur-1", "Show orders", "SELECT id FROM orders LIMIT 5",
                "SELECT id FROM orders", "Orders", "en", 5, 10, 10, 5, 3, 25L, true, false, false, true, true,
                "NEXT_PAGE", false, false, null, null, null, null);
        assertThat(legacy.effectiveLoadedStartOffset()).isEqualTo(10);
        assertThat(legacy.deterministicSummary()).isNull();

        // Same-offset lower-count call does not regress high-water
        StoredCursorSnapshot sameOffLower = fwd.withCursorAdvance(10, 2, null, true, false, false);
        assertThat(sameOffLower.currentOffset()).isEqualTo(10);
        assertThat(sameOffLower.lastReturnedCount()).isEqualTo(5);

        // Public map exposes displayOffset and excludes internal fields
        Map<String, Object> publicMap = fwd.toPublicPageMap();
        assertThat(publicMap.get("offset")).isEqualTo(5);
        assertThat(publicMap.get("page")).isEqualTo(2);
        assertThat(publicMap.get("deterministicSummary")).isEqualTo(true);
        assertThat(publicMap.get("maxOffset")).isEqualTo(100);
        assertThat(publicMap).doesNotContainKeys("cursorId", "baseSql");
    }

    @Test
    void forBoundaryNoticeClearsCursorIdZeroesCountAndSetsHasMoreFalse() {
        PaginationCursorRecord record = new PaginationCursorRecord("cur-1", "scope-1", "conv-1", "Show orders",
                "SELECT id FROM orders LIMIT 5", "SELECT id FROM orders", "Orders", "en", 5, 10, 5, 25L, true, false,
                false, true, 1, 1_000L, 60_000L);
        PageInfo pageInfo = new PageInfo(10, 5, 3, false, null, "v1.prev", true, "GOTO_PAGE", "Show orders",
                "SELECT id FROM orders LIMIT 5", false, "v1.rep", false, false, true, 100,
                BoundaryCode.PAGE_OUT_OF_RANGE);

        StoredCursorSnapshot notice = StoredCursorSnapshot.forBoundaryNotice(record, pageInfo);
        assertThat(notice.cursorId()).isNull();
        assertThat(notice.lastReturnedCount()).isZero();
        assertThat(notice.hasMore()).isFalse();
        assertThat(notice.continuation()).isTrue();
        assertThat(notice.continuationAction()).isEqualTo("GOTO_PAGE");
        assertThat(notice.deterministicSummary()).isTrue();
        assertThat(notice.maxOffset()).isEqualTo(100);
        assertThat(notice.boundaryCode()).isEqualTo(BoundaryCode.PAGE_OUT_OF_RANGE);
        assertThat(notice.toPublicPageMap().get("hasMore")).isEqualTo(false);
        assertThat(notice.toPublicPageMap().get("offset")).isEqualTo(10);
        assertThat(notice.toPublicPageMap().get("boundaryCode")).isEqualTo("PAGE_OUT_OF_RANGE");

        StoredCursorSnapshot noticeLangOverride = StoredCursorSnapshot.forBoundaryNotice(record, pageInfo, "ar");
        assertThat(noticeLangOverride.language()).isEqualTo("ar");
    }
}
