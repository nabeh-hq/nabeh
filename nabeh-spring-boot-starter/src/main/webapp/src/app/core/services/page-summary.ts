/**
 * Normative predicate mirroring ContinuationAnswerFormatter.pageSummaryKey in nabeh-core.
 * Verified against nabeh-core/src/test/resources/i18n/page-summary-cases.json.
 */
export function selectPageSummaryKey(
  offset: number,
  returnedCount: number,
  hasMore: boolean,
  capReached: boolean,
  reportRecommended: boolean,
  hasTotal: boolean,
  scalarAggregate = false
): string {
  if (returnedCount === 0) {
    if (scalarAggregate) {
      return 'continuation.exhausted.scalar';
    }
    return hasTotal ? 'continuation.exhausted.rowsWithTotal' : 'continuation.exhausted.rows';
  }
  if (capReached) {
    if (reportRecommended) {
      return hasTotal
        ? 'continuation.pageSummary.capReachedReportWithTotal'
        : 'continuation.pageSummary.capReachedReport';
    }
    return hasTotal
      ? 'continuation.pageSummary.capReachedNarrowWithTotal'
      : 'continuation.pageSummary.capReachedNarrow';
  }
  if (!hasMore) {
    if (offset === 0) {
      return 'continuation.pageSummary.all';
    }
    return hasTotal
      ? 'continuation.pageSummary.finalWithTotal'
      : 'continuation.pageSummary.final';
  }
  return hasTotal
    ? 'continuation.pageSummary.moreWithTotal'
    : 'continuation.pageSummary.more';
}
