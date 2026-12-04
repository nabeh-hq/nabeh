package io.github.nabehhq.nabeh.savedquery.schedule;

import org.jspecify.annotations.Nullable;

import io.github.nabehhq.nabeh.api.ReportOrigin;
import io.github.nabehhq.nabeh.api.ReportStatus;

/**
 * Terminal-status hook for scheduled runs. Looked up lazily from the report service so admitting a slot does not
 * construct this listener eagerly.
 */
public interface ScheduleRunListener {

    void onTerminal(String savedQueryId, String reportId, @Nullable ReportOrigin origin, ReportStatus status,
            @Nullable String errorCode);
}
