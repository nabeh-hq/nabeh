package io.github.nabehhq.nabeh.api;

/**
 * Report generation progress stage, exposed via {@code progressStage}.
 */
public enum ReportStage {
    QUEUED, PLANNING, VALIDATING, STREAMING, FINALIZING, DONE
}
