package io.github.nabehhq.nabeh.core.continuation;

import java.io.InputStream;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.nabehhq.nabeh.api.BoundaryCode;
import io.github.nabehhq.nabeh.core.i18n.MessageRef;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class ContinuationAnswerFormatterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    record PageSummaryCase(String name, int offset, int returnedCount, Long totalRowCount, boolean hasMore,
            boolean capReached, boolean reportRecommended, boolean scalarAggregate, String expectedKey) {
    }

    @Test
    void pageSummaryMatchesSharedFixture() throws Exception {
        List<PageSummaryCase> cases;
        try (InputStream in = getClass().getResourceAsStream("/i18n/page-summary-cases.json")) {
            assertThat(in).isNotNull();
            cases = JSON.readValue(in, new TypeReference<>() {
            });
        }
        assertThat(cases).isNotEmpty();
        for (PageSummaryCase tc : cases) {
            MessageRef ref = ContinuationAnswerFormatter.pageSummary(tc.offset(), tc.returnedCount(),
                    tc.totalRowCount(), tc.hasMore(), tc.capReached(), tc.reportRecommended(), 100,
                    tc.scalarAggregate());
            assertThat(ref.key()).as("case=%s", tc.name()).isEqualTo(tc.expectedKey());
            if (tc.returnedCount() > 0) {
                assertThat(ref.args()).containsEntry("start", (long) tc.offset() + 1L)
                        .containsEntry("end", (long) tc.offset() + tc.returnedCount()).containsEntry("maxOffset", 100);
                if (tc.totalRowCount() != null) {
                    assertThat(ref.args()).containsEntry("total", tc.totalRowCount());
                } else {
                    assertThat(ref.args()).doesNotContainKey("total");
                }
            }
        }
    }

    @Test
    void pageOutOfRangeComputesTotalPagesWhenTotalIsKnown() {
        MessageRef withTotal = ContinuationAnswerFormatter.pageOutOfRange(5, 25L, 10);
        assertThat(withTotal.key()).isEqualTo("continuation.boundary.pageOutOfRangeWithTotal");
        assertThat(withTotal.args()).containsEntry("targetPage", 5).containsEntry("totalPages", 3L)
                .containsEntry("total", 25L);

        MessageRef noTotal = ContinuationAnswerFormatter.pageOutOfRange(5, null, 10);
        assertThat(noTotal.key()).isEqualTo("continuation.boundary.pageOutOfRange");
        assertThat(noTotal.args()).containsEntry("targetPage", 5).doesNotContainKeys("totalPages", "total");
    }

    @Test
    void showAllCeilingAndCapExceededUseStringSelectArgs() {
        MessageRef narrow = ContinuationAnswerFormatter.showAllCeiling(50, Integer.MAX_VALUE, false);
        assertThat(narrow.key()).isEqualTo("continuation.boundary.showAllCeiling");
        assertThat(narrow.args()).containsEntry("variant", "narrow").containsEntry("ceiling", 50)
                .doesNotContainKey("maxOffset");

        MessageRef reportCap = ContinuationAnswerFormatter.showAllCeiling(50, 200, true);
        assertThat(reportCap.args()).containsEntry("variant", "reportWithCap").containsEntry("maxOffset", 200);

        MessageRef capYes = ContinuationAnswerFormatter.capExceeded(200, true);
        assertThat(capYes.key()).isEqualTo("continuation.boundary.capExceeded");
        assertThat(capYes.args()).containsEntry("report", "yes").containsEntry("maxOffset", 200);

        MessageRef capNo = ContinuationAnswerFormatter.capExceeded(200, false);
        assertThat(capNo.args()).containsEntry("report", "no");
    }

    @Test
    void boundaryKeyCoversEveryBoundaryCode() {
        for (BoundaryCode code : BoundaryCode.values()) {
            assertThat(ContinuationAnswerFormatter.boundaryKey(code, false, false)).startsWith("continuation.");
            assertThat(ContinuationAnswerFormatter.boundaryKey(code, true, false)).startsWith("continuation.");
            assertThat(ContinuationAnswerFormatter.boundaryKey(code, true, true)).startsWith("continuation.");
        }
    }
}
