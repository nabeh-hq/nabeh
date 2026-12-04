package io.github.nabehhq.nabeh.api;

/**
 * Who admitted a report. Set only by server code: a client cannot choose {@link #SCHEDULE}, and a manual run cannot
 * occupy a {@code sched:} slot.
 */
public enum ReportOrigin {
    /** Planned from a question. */
    QUESTION,
    /** Manual replay of a saved query. */
    SAVED,
    /** Clock-fired replay of a saved query. */
    SCHEDULE
}
