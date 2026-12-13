export type ReportFormat = 'csv' | 'xlsx';

export interface CreateReportRequest {
  question?: string | null;
  cursor?: string | null;
  format?: ReportFormat;
  conversationId?: string | null;
  timezone?: string | null;
}

export type ReportStatus =
  | 'QUEUED'
  | 'GENERATING'
  | 'READY'
  | 'FAILED'
  | 'CANCELLED'
  | 'DELETED';

export interface ReportCapabilities {
  enabled: boolean;
  formats: string[];
  maxRows: number;
  maxBytes: number;
  anonymousAllowed: boolean;
  /** False when this caller is anonymous and anonymous reports are disabled. */
  callerAllowed?: boolean;
}

export interface ReportStatusResponse {
  reportId: string;
  question: string;
  format: ReportFormat;
  status: ReportStatus;
  progressStage: string;
  rowCount: number;
  byteSize: number;
  estimatedScanRows: number;
  createdAt: string;
  updatedAt: string;
  expiresAt: string;
  errorCode?: string | null;
  errorMessage?: string | null;
  statusUrl: string;
  downloadUrl?: string | null;
  /** Present when the report was produced by a saved-query favorite (§9.5). */
  savedQueryId?: string | null;
  /** QUESTION, SAVED, or SCHEDULE. Null on rows written before origin existed. */
  origin?: 'QUESTION' | 'SAVED' | 'SCHEDULE' | null;
}

export type ReportSort =
  | 'createdAt:desc'
  | 'createdAt:asc'
  | 'byteSize:desc'
  | 'rowCount:desc'
  | 'expiresAt:asc';

export type ReportKpiFilter = 'ACTIVE' | 'READY' | 'SOON' | 'FAILED';

export interface ReportSummary {
  totalCount: number;
  activeCount: number;
  readyCount: number;
  readyBytes: number;
  expiringSoonCount: number;
  failedCount: number;
}

export interface ReportListResponse {
  items: ReportStatusResponse[];
  nextCursor?: string | null;
  page?: number;
  size?: number;
  total?: number;
  totalPages?: number;
  summary?: ReportSummary | null;
}

export interface ReportDownloadTarget {
  type: 'PRE_SIGNED' | 'STREAM';
  url: string;
}

export function isActiveReport(report: ReportStatusResponse): boolean {
  return report.status === 'QUEUED' || report.status === 'GENERATING';
}
