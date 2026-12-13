import { ReportFormat, ReportStatus } from './report.models';
import { ScheduleNotifications, ScheduleNotificationsRequest } from './notification.models';

/** One saved-query favorite as the API returns it (§7 / Appendix A). */
export interface SavedQuery {
  savedQueryId: string;
  name: string;
  /** Null with sqlRedacted=true when withheld from a non-creator (§10). */
  sql: string | null;
  format: ReportFormat;
  createdAt: string;
  updatedAt: string;
  lastUsedAt?: string | null;
  lastRunAt?: string | null;
  lastReportId?: string | null;
  lastRunBy?: string | null;
  lastRunStatus?: ReportStatus | null;
  lastErrorCode?: string | null;
  lastErrorMessage?: string | null;
  sqlRedacted: boolean;
  /** True when the caller is the creator: the only actor who may edit/delete. */
  mine: boolean;
  /** Creator actor id, for the drawer's "created by" label. */
  createdBy: string;
  /** True when the caller performed the latest run ("last run" vs "last run by …"). */
  runnerIsCaller: boolean;
  /** How many schedules this favorite has. */
  scheduleCount: number;
}

export interface Schedule {
  scheduleId: string;
  savedQueryId: string;
  savedQueryName?: string | null;
  name: string;
  format: string;
  kind: 'ONCE' | 'RECURRING';
  enabled: boolean;
  paused: boolean;
  pausedReason?: string | null;
  cron?: string | null;
  runAt?: string | null;
  timezone: string;
  summary: string;
  nextFireAt?: string | null;
  consecutiveFailures: number;
  lastRunAt?: string | null;
  lastReportId?: string | null;
  lastOutcome?: string | null;
  mine: boolean;
  notifications?: ScheduleNotifications | null;
}

export interface ScheduleRequest {
  name?: string | null;
  enabled?: boolean | null;
  format?: string | null;
  kind?: 'ONCE' | 'RECURRING' | null;
  timezone?: string | null;
  preset?: 'DAILY' | 'WEEKDAYS' | 'WEEKLY' | 'MONTHLY' | null;
  time?: string | null;
  daysOfWeek?: string[] | null;
  dayOfMonth?: number | null;
  cron?: string | null;
  runAt?: string | null;
  notifications?: ScheduleNotificationsRequest | null;
}

export interface SchedulePreview {
  kind: string;
  cron?: string | null;
  runAt?: string | null;
  timezone: string;
  summary: string;
  nextFireAt: string;
}

export interface ScheduleRun {
  runId: string;
  scheduleId: string;
  scheduledFor: string;
  firedAt: string;
  outcome: string;
  reportId?: string | null;
  reportStatus?: string | null;
  errorCode?: string | null;
  errorMessage?: string | null;
}

export interface ScheduleRunsResponse {
  items: ScheduleRun[];
}

export interface SavedQueryCapabilities {
  enabled: boolean;
  canSave: boolean;
  canRun: boolean;
  anonymous: boolean;
  /** "deployment" shows the persistent sharing warning in the drawer. */
  scope: 'tenant' | 'deployment';
  formats: string[];
  /** False when the ticker is off. The dialog is hidden; stored definitions stay. */
  scheduling: boolean;
  /** Whole days from nabeh.report.ttl, at least 1. */
  reportTtlDays: number;
}

export type SavedQuerySort =
  | 'lastUsedAt:desc'
  | 'createdAt:desc'
  | 'createdAt:asc'
  | 'updatedAt:desc'
  | 'lastRunAt:desc'
  | 'name:asc'
  | 'scheduleCount:desc';

export type SavedQueryFacet = 'all' | 'mine' | 'scheduled' | 'attention';
export type TimePreset = 'all' | '24h' | '7d' | '30d';

export interface SavedQueryListResponse {
  items: SavedQuery[];
  nextCursor?: string | null;
  page?: number;
  size?: number;
  total?: number;
  totalPages?: number;
  creators?: string[];
  attentionCount?: number;
}

export interface SavedQuerySaveRequest {
  name: string;
  sql: string;
  stripTrailingLimit?: boolean;
}

export interface SavedQueryPatchRequest {
  name?: string | null;
  sql?: string | null;
  format?: string | null;
  stripTrailingLimit?: boolean;
}

export interface SavedQueryRunRequest {
  format?: string | null;
  timezone?: string | null;
}

/** One inline violation from a 422 INVALID_SQL ProblemDetail (§9.4). */
export interface SavedQueryViolation {
  code: string;
  message: string;
  offendingToken?: string | null;
}

/** "Needs attention": the latest attempt failed on the SQL itself (§6.5). */
export function needsAttention(query: SavedQuery): boolean {
  return (
    query.lastRunStatus === 'FAILED' &&
    (query.lastErrorCode === 'QUERY_REJECTED' ||
      query.lastErrorCode === 'SQL_SCHEMA_MISMATCH')
  );
}
