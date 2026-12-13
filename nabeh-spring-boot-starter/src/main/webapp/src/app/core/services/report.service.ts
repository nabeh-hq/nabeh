import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { MessageService } from 'primeng/api';
import { Observable, Subscription } from 'rxjs';
import { ApiService } from './api.service';
import { LayoutService } from './layout.service';
import {
  CreateReportRequest,
  ReportCapabilities,
  ReportDownloadTarget,
  ReportFormat,
  ReportListResponse,
  ReportSort,
  ReportStatusResponse,
  ReportSummary,
  isActiveReport
} from '../models/report.models';
import { TimePreset } from '../models/saved-query.models';
import { isDateRangeInvalid, localDateTimeToIso, presetCutoffIso } from '../../shared/utils/date-range';

const FILTER_DEBOUNCE_MS = 250;

/**
 * Report export client. Polls the list endpoint while a report is active and
 * stops once every report has reached a terminal state.
 */
@Injectable({
  providedIn: 'root'
})
export class ReportService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);
  private readonly layout = inject(LayoutService);
  private readonly messageService = inject(MessageService);
  private readonly destroyRef = inject(DestroyRef);

  readonly capabilities = signal<ReportCapabilities | null>(null);
  readonly reports = signal<ReportStatusResponse[]>([]);
  readonly loading = signal(false);
  readonly loadError = signal(false);
  readonly drawerOpen = signal(false);
  /** Report IDs currently active that this session is watching for completion. */
  private readonly watchedActiveIds = signal<ReadonlySet<string>>(new Set());
  /** Report IDs that became READY during this session while away from Reports. */
  readonly readyAttentionIds = signal<ReadonlySet<string>>(new Set());
  /** Newly ready report IDs highlighted on Reports during the visit that acknowledged them. */
  readonly recentlyReadyIds = signal<ReadonlySet<string>>(new Set());
  readonly nextCursor = signal<string | null>(null);
  readonly page = signal(0);
  readonly size = signal(20);
  readonly total = signal(0);
  readonly totalPages = signal(0);
  readonly summary = signal<ReportSummary | null>(null);

  /** Scopes the Reports view to runs generated from one saved query. */
  readonly savedQueryId = signal<string | null>(null);
  /** Report to inspect/highlight when jumping from another view or clicking Inspect. */
  readonly highlightedId = signal<string | null>(null);
  readonly inspectorReportId = signal<string | null>(null);

  /** Shell-mounted scheduled report dialog state (single global instance in app.html). */
  readonly dialogReportId = signal<string | null>(null);
  readonly dialogScheduleName = signal('');
  readonly dialogAutoDownload = signal(false);
  readonly dialogOpen = signal(false);

  readonly sort = signal<ReportSort>('createdAt:desc');
  readonly filter = signal('');
  readonly createdPreset = signal<TimePreset>('all');
  readonly createdFrom = signal('');
  readonly createdTo = signal('');
  readonly status = signal('all');
  readonly origin = signal('all');
  readonly format = signal<'all' | ReportFormat>('all');
  readonly expiry = signal<'all' | 'active' | 'soon' | 'expired'>('all');
  readonly minRows = signal<number | null>(null);
  readonly maxRows = signal<number | null>(null);
  readonly minMb = signal<number | null>(null);
  readonly maxMb = signal<number | null>(null);

  readonly visible = computed(() => {
    const capabilities = this.capabilities();
    if (!capabilities || capabilities.enabled !== true) return false;
    // Older backends omit callerAllowed; default to the enabled flag so the
    // menu is not hidden against a server that predates this field.
    return capabilities.callerAllowed !== false;
  });
  readonly activeCount = computed(() =>
    Math.max(
      this.summary()?.activeCount ?? 0,
      this.reports().filter(isActiveReport).length,
      this.watchedActiveIds().size
    )
  );
  readonly readyAttentionCount = computed(() => this.readyAttentionIds().size);
  readonly availableFormats = computed(() => {
    const formats = this.capabilities()?.formats;
    if (!formats) return [] as ReportFormat[];
    return formats.filter((f): f is ReportFormat => f === 'csv' || f === 'xlsx');
  });
  readonly createdActive = computed(
    () => this.createdPreset() !== 'all' || Boolean(this.createdFrom() || this.createdTo())
  );
  readonly activeFilterCount = computed(() => {
    let count = 0;
    if (this.status() !== 'all') count++;
    if (this.origin() !== 'all') count++;
    if (this.format() !== 'all') count++;
    if (this.expiry() !== 'all') count++;
    if (this.createdActive()) count++;
    if (this.minRows() !== null || this.maxRows() !== null) count++;
    if (this.minMb() !== null || this.maxMb() !== null) count++;
    return count;
  });

  private pollTimer: ReturnType<typeof setTimeout> | null = null;
  private filterTimer: ReturnType<typeof setTimeout> | null = null;
  private listSub: Subscription | null = null;
  private readonly watchedSubs = new Map<string, Subscription>();
  private readonly notifiedTerminalIds = new Set<string>();
  private readonly iframeCleanupTimers = new Set<ReturnType<typeof setTimeout>>();
  private destroyed = false;

  constructor() {
    this.destroyRef.onDestroy(() => {
      this.destroyed = true;
      this.clearPoll();
      this.listSub?.unsubscribe();
      for (const sub of this.watchedSubs.values()) {
        sub.unsubscribe();
      }
      this.watchedSubs.clear();
      for (const timer of this.iframeCleanupTimers) {
        clearTimeout(timer);
      }
      this.iframeCleanupTimers.clear();
      if (this.filterTimer) clearTimeout(this.filterTimer);
    });
  }

  loadCapabilities(): void {
    this.http.get<ReportCapabilities>(this.api.reportCapabilitiesUrl).subscribe({
      next: capabilities => {
        this.capabilities.set(capabilities);
        if (capabilities.enabled) {
          this.refresh();
        }
      },
      error: (error: HttpErrorResponse) => {
        // The endpoint is absent when report generation is disabled. That is the
        // normal state, not an error worth surfacing in the UI.
        if (error.status !== 404) {
          console.warn('Report capabilities unavailable:', error.message);
        }
        this.capabilities.set(null);
      }
    });
  }

  refresh(): void {
    this.fetchList(true);
  }

  private pollRefresh(): void {
    if (this.loading()) {
      // Do not interrupt an in-flight user request; keep the polling cadence alive.
      this.scheduleNextPoll();
      return;
    }
    this.fetchList(false);
  }

  private fetchList(abortPrevious: boolean): void {
    if (!this.visible()) return;
    if (abortPrevious) {
      this.listSub?.unsubscribe();
    } else if (this.loading()) {
      this.scheduleNextPoll();
      return;
    }

    const params = this.buildListParams();
    this.loading.set(true);
    this.loadError.set(false);
    this.listSub = this.http.get<ReportListResponse>(this.api.reportsUrl, { params }).subscribe({
      next: response => {
        const total = response.total ?? response.items.length;
        if (response.items.length === 0 && this.page() > 0 && total > 0) {
          const last = Math.max(0, Math.ceil(total / this.size()) - 1);
          this.page.set(Math.min(this.page() - 1, last));
          this.fetchList(true);
          return;
        }
        this.loading.set(false);
        this.notifyTransitions(this.reports(), response.items);
        this.syncWatchedWithList(response.items);
        this.reports.set(response.items);
        this.nextCursor.set(response.nextCursor ?? null);
        this.total.set(total);
        this.totalPages.set(response.totalPages ?? (total === 0 ? 0 : Math.ceil(total / this.size())));
        if (response.summary) {
          this.summary.set(response.summary);
        }
        this.includeHighlighted(response.items);
        if (!abortPrevious) {
          this.pollMissingWatched(response.items);
        }
        this.scheduleNextPoll();
      },
      error: error => {
        this.loading.set(false);
        this.loadError.set(true);
        // Transient list failures back off to 10 s instead of hammering the
        // endpoint every 2 s; the next successful poll returns to the 2 s cadence.
        this.scheduleNextPoll(10000);
        if (error.status !== 404) {
          console.warn('Report list unavailable:', error.message);
        }
      }
    });
  }

  loadMore(): void {
    const cursor = this.nextCursor();
    if (!cursor || this.loading()) return;
    const params = this.buildListParams(cursor);
    this.loading.set(true);
    this.http.get<ReportListResponse>(this.api.reportsUrl, { params }).subscribe({
      next: response => {
        this.loading.set(false);
        this.reports.update(items => [...items, ...response.items]);
        this.nextCursor.set(response.nextCursor ?? null);
      },
      error: () => this.loading.set(false)
    });
  }

  setFilter(query: string): void {
    this.filter.set(query);
    if (this.filterTimer) clearTimeout(this.filterTimer);
    this.filterTimer = setTimeout(() => {
      this.filterTimer = null;
      this.highlightedId.set(null);
      this.page.set(0);
      this.refresh();
    }, FILTER_DEBOUNCE_MS);
  }

  applyFilterChange(): void {
    this.highlightedId.set(null);
    this.page.set(0);
    this.refresh();
  }

  resetFilters(): void {
    this.clearFilterSignals();
    this.page.set(0);
    this.refresh();
  }

  private clearFilterSignals(): void {
    if (this.filterTimer) {
      clearTimeout(this.filterTimer);
      this.filterTimer = null;
    }
    this.highlightedId.set(null);
    this.filter.set('');
    this.createdPreset.set('all');
    this.createdFrom.set('');
    this.createdTo.set('');
    this.status.set('all');
    this.origin.set('all');
    this.format.set('all');
    this.expiry.set('all');
    this.minRows.set(null);
    this.maxRows.set(null);
    this.minMb.set(null);
    this.maxMb.set(null);
  }

  private hasActiveFilters(): boolean {
    return Boolean(
      this.savedQueryId() ||
      this.filter().trim() ||
      this.activeFilterCount() > 0
    );
  }

  /** Non-mutating lookup used by the Saved Queries Workbench inspector. */
  listForSavedQuery(savedQueryId: string, size = 5): Observable<ReportListResponse> {
    return this.http.get<ReportListResponse>(this.api.reportsUrl, {
      params: { savedQueryId, page: '0', size: String(size) }
    });
  }

  getReport(reportId: string): Observable<ReportStatusResponse> {
    return this.http.get<ReportStatusResponse>(this.api.reportUrl(reportId));
  }

  private buildListParams(cursor?: string): Record<string, string> {
    const params: Record<string, string> = {
      limit: String(this.size()),
      page: String(this.page()),
      size: String(this.size())
    };
    if (cursor) params['cursor'] = cursor;
    const savedQueryId = this.savedQueryId();
    if (savedQueryId) params['savedQueryId'] = savedQueryId;

    const query = this.filter().trim();
    if (query) params['q'] = query;

    const sort = this.sort();
    if (sort !== 'createdAt:desc') params['sort'] = sort;

    if (!isDateRangeInvalid(this.createdFrom(), this.createdTo())) {
      const createdFrom = this.createdFrom()
        ? localDateTimeToIso(this.createdFrom())
        : presetCutoffIso(this.createdPreset());
      const createdTo = localDateTimeToIso(this.createdTo());
      if (createdFrom) params['createdFrom'] = createdFrom;
      if (createdTo) params['createdTo'] = createdTo;
    }

    if (this.status() !== 'all') params['status'] = this.status();
    if (this.origin() !== 'all') params['origin'] = this.origin();
    if (this.format() !== 'all') params['format'] = this.format();
    if (this.expiry() !== 'all') params['expiry'] = this.expiry();

    const minR = this.minRows();
    const maxR = this.maxRows();
    if (!(minR !== null && maxR !== null && minR > maxR)) {
      if (minR !== null && minR >= 0) params['minRows'] = String(minR);
      if (maxR !== null && maxR >= 0) params['maxRows'] = String(maxR);
    }

    const minM = this.minMb();
    const maxM = this.maxMb();
    if (!(minM !== null && maxM !== null && minM > maxM)) {
      if (minM !== null && minM >= 0) {
        params['minBytes'] = String(Math.round(minM * 1024 * 1024));
      }
      if (maxM !== null && maxM >= 0) {
        params['maxBytes'] = String(Math.round(maxM * 1024 * 1024));
      }
    }
    return params;
  }

  create(question: string, format: ReportFormat, conversationId?: string): void {
    if (!question || !question.trim()) return;
    this.submitReport({
      // Send the exact question that produced the visible result set; the backend
      // re-plans it rather than trusting client-side row samples.
      question,
      format,
      conversationId: conversationId ?? null,
      timezone: this.browserTimezone()
    });
  }

  /**
   * Queues a full report directly from an active pagination/report cursor (zero LLM calls).
   */
  exportFromCursor(cursor: string, format: ReportFormat, conversationId?: string): void {
    if (!cursor || !cursor.trim()) return;
    this.submitReport({
      cursor: cursor.trim(),
      format,
      conversationId: conversationId ?? null,
      timezone: this.browserTimezone()
    });
  }

  private submitReport(payload: CreateReportRequest): void {
    const idempotencyKey = this.newIdempotencyKey();
    this.http.post<ReportStatusResponse>(this.api.reportsUrl, payload, {
      headers: { 'Idempotency-Key': idempotencyKey }
    }).subscribe({
      next: report => {
        const active = isActiveReport(report);
        if (active) {
          this.watchActive(report.reportId);
        } else {
          this.notifiedTerminalIds.add(report.reportId);
          if (report.status === 'READY') {
            this.markReadyAttention(report.reportId);
          }
        }
        this.messageService.add({
          severity: 'success',
          summary: active ? 'Export queued' : 'Export ready',
          detail: active
            ? "We'll notify you when it's ready."
            : this.readyDetail(report),
          life: active ? 4000 : 6000
        });
        this.reports.update(items => [report, ...items.filter(item => item.reportId !== report.reportId)]);
        this.scheduleNextPoll(1000);
      },
      error: (error: HttpErrorResponse) => {
        this.messageService.add({
          severity: 'error',
          summary: 'Export failed',
          detail: this.errorDetail(error),
          life: 6000
        });
      }
    });
  }

  /**
   * Adopts a report created elsewhere (the saved-query run dialog) into the
   * local list and resumes polling. The caller shows its own toast, so this
   * stays silent.
   */
  adopt(report: ReportStatusResponse): void {
    if (isActiveReport(report)) {
      this.watchActive(report.reportId);
    } else if (report.status === 'READY') {
      this.notifiedTerminalIds.add(report.reportId);
      this.markReadyAttention(report.reportId);
    }
    this.reports.update(items => [report, ...items.filter(item => item.reportId !== report.reportId)]);
    this.scheduleNextPoll(1000);
  }

  isRecentlyReady(reportId: string): boolean {
    return this.recentlyReadyIds().has(reportId);
  }

  /**
   * Acknowledges session-ready reports when the user visits the Reports page,
   * clearing the rail badge while keeping newly-ready cards highlighted for this visit.
   */
  markReportsViewed(): void {
    const pending = this.readyAttentionIds();
    if (pending.size === 0) return;
    this.recentlyReadyIds.update(existing => {
      const next = new Set(existing);
      for (const id of pending) next.add(id);
      return next;
    });
    this.readyAttentionIds.set(new Set());
  }

  cancel(reportId: string): void {
    this.http.post<void>(this.api.reportCancelUrl(reportId), {}).subscribe({
      next: () => {
        this.messageService.add({
          severity: 'info',
          summary: 'Report cancelled',
          detail: 'The report will stop after the current row batch.',
          life: 3000
        });
        this.refresh();
      },
      error: (error: HttpErrorResponse) => this.toastError('Cancel failed', error)
    });
  }

  delete(reportId: string): void {
    this.http.delete<void>(this.api.reportUrl(reportId)).subscribe({
      next: () => {
        this.unwatchActive(reportId);
        this.dismissReportAttention(reportId);
        if (this.inspectorReportId() === reportId) {
          this.inspectorReportId.set(null);
        }
        if (this.highlightedId() === reportId) {
          this.highlightedId.set(null);
        }
        this.reports.update(items => items.filter(item => item.reportId !== reportId));
        this.messageService.add({
          severity: 'info',
          summary: 'Report deleted',
          detail: 'The report and its file were removed.',
          life: 3000
        });
        this.refresh();
      },
      error: (error: HttpErrorResponse) => this.toastError('Delete failed', error)
    });
  }

  openReportDialog(reportId: string, scheduleName = '', autoDownload = false): void {
    this.dialogReportId.set(reportId);
    this.dialogScheduleName.set(scheduleName);
    this.dialogAutoDownload.set(autoDownload);
    this.dialogOpen.set(true);
  }

  onDialogVisibleChange(visible: boolean): void {
    this.dialogOpen.set(visible);
    if (!visible) {
      this.dialogAutoDownload.set(false);
    }
  }

  download(report: ReportStatusResponse): void {
    this.downloadInPlace(report, true);
  }

  downloadInPlace(report: ReportStatusResponse, fromUserClick: boolean): void {
    this.dismissReportAttention(report.reportId);
    this.http
      .get<ReportDownloadTarget>(this.api.reportDownloadUrl(report.reportId), {
        headers: { Accept: 'application/json' }
      })
      .subscribe({
        next: target => {
          if (!target?.url) return;
          if (target.type === 'STREAM') {
            this.triggerAnchorDownload(target.url);
          } else if (fromUserClick) {
            window.open(target.url, '_blank', 'noopener');
          } else {
            this.triggerHiddenIframeDownload(target.url);
          }
        },
        error: (error: HttpErrorResponse) => {
          if (error.status !== 401 && error.status !== 403) {
            this.toastError('Download failed', error);
          }
        }
      });
  }

  private triggerAnchorDownload(url: string): void {
    if (typeof document === 'undefined') return;
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.setAttribute('download', '');
    anchor.style.display = 'none';
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
  }

  private triggerHiddenIframeDownload(url: string): void {
    if (typeof document === 'undefined') return;
    const iframe = document.createElement('iframe');
    iframe.src = url;
    iframe.style.display = 'none';
    iframe.setAttribute('aria-hidden', 'true');
    document.body.appendChild(iframe);
    const timer = setTimeout(() => {
      this.iframeCleanupTimers.delete(timer);
      iframe.remove();
    }, 60_000);
    this.iframeCleanupTimers.add(timer);
  }

  toggleDrawer(): void {
    this.drawerOpen.update(open => !open);
    if (this.drawerOpen()) {
      this.markReportsViewed();
      this.refresh();
    } else {
      this.recentlyReadyIds.set(new Set());
    }
  }

  /** Opens Reports and brings this run's file to the top / opens its inspector. */
  showReport(reportId: string): void {
    this.clearFilterSignals();
    this.savedQueryId.set(null);
    this.page.set(0);
    this.highlightedId.set(reportId);
    this.inspectorReportId.set(reportId);
    this.drawerOpen.set(true);
    this.markReportsViewed();
    this.dismissReportAttention(reportId);
    this.refresh();
  }

  /** Opens Reports scoped to all runs produced by one saved query. */
  openForSavedQuery(savedQueryId: string): void {
    this.clearFilterSignals();
    this.savedQueryId.set(savedQueryId);
    this.inspectorReportId.set(null);
    this.page.set(0);
    this.drawerOpen.set(true);
    this.markReportsViewed();
    this.refresh();
  }

  /** Opens Reports with the slide-over inspector focused on a specific report. */
  openInspector(reportId: string): void {
    this.inspectorReportId.set(reportId);
    this.markReportsViewed();
    this.dismissReportAttention(reportId);
    if (!this.drawerOpen()) {
      this.drawerOpen.set(true);
      this.refresh();
    }
  }

  /** Opens the Reports view (idempotently) and refreshes the list. */
  openDrawer(): void {
    this.markReportsViewed();
    if (this.drawerOpen()) return;
    this.drawerOpen.set(true);
    this.refresh();
  }

  closeDrawer(): void {
    this.drawerOpen.set(false);
    this.inspectorReportId.set(null);
    this.highlightedId.set(null);
    this.recentlyReadyIds.set(new Set());
  }

  /**
   * The list is paged, so the run's file may not be in the first page. Fetch
   * it and place it first when the caller asked to see that report.
   */
  private includeHighlighted(listed: ReportStatusResponse[]): void {
    const reportId = this.highlightedId();
    if (!reportId || this.page() > 0 || this.hasActiveFilters() || listed.some(item => item.reportId === reportId)) {
      return;
    }
    this.http.get<ReportStatusResponse>(this.api.reportUrl(reportId)).subscribe({
      next: report => {
        this.reports.update(items =>
          items.some(item => item.reportId === reportId) ? items : [report, ...items]
        );
      },
      error: () => {
        this.messageService.add({
          severity: 'warn',
          summary: 'Report unavailable',
          detail: 'That run’s file is no longer available.',
          life: 4000
        });
      }
    });
  }

  private scheduleNextPoll(delayOverride?: number): void {
    this.clearPoll();
    if (this.destroyed || !this.visible()) return;
    if (this.activeCount() === 0) return;
    const delay = delayOverride ?? 2000;
    this.pollTimer = setTimeout(() => {
      this.pollTimer = null;
      this.pollRefresh();
    }, delay);
  }

  private clearPoll(): void {
    if (this.pollTimer) {
      clearTimeout(this.pollTimer);
      this.pollTimer = null;
    }
  }

  private newIdempotencyKey(): string {
    if (typeof crypto !== 'undefined' && crypto.randomUUID) {
      return crypto.randomUUID();
    }
    return `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  }

  /**
   * Notifies a transition from an active report to READY/FAILED. User-initiated
   * cancellations already toast from {@link #cancel}, so they are not repeated.
   */
  private notifyTransitions(previous: ReportStatusResponse[], next: ReportStatusResponse[]): void {
    const activeIds = new Set<string>(this.watchedActiveIds());
    for (const old of previous) {
      if (isActiveReport(old)) activeIds.add(old.reportId);
    }
    if (activeIds.size === 0) return;

    const nextById = new Map(next.map(report => [report.reportId, report]));
    for (const reportId of activeIds) {
      const updated = nextById.get(reportId);
      if (!updated || isActiveReport(updated)) continue;
      this.handleTerminalTransition(updated);
    }
  }

  private syncWatchedWithList(items: ReportStatusResponse[]): void {
    for (const item of items) {
      if (isActiveReport(item)) {
        this.watchActive(item.reportId);
      }
    }
  }

  /**
   * Checks any active session-watched reports that did not appear in the polled
   * list (e.g. because Reports page filters or pagination excluded them).
   */
  private pollMissingWatched(listed: ReportStatusResponse[]): void {
    const watched = this.watchedActiveIds();
    if (watched.size === 0) return;
    const listedIds = new Set(listed.map(item => item.reportId));
    for (const reportId of watched) {
      if (listedIds.has(reportId) || this.watchedSubs.has(reportId)) continue;
      const sub = this.getReport(reportId).subscribe({
        next: report => {
          this.watchedSubs.delete(reportId);
          if (this.destroyed) return;
          if (!isActiveReport(report)) {
            this.handleTerminalTransition(report);
            if (this.activeCount() === 0) {
              this.clearPoll();
            }
          }
        },
        error: (error: HttpErrorResponse) => {
          this.watchedSubs.delete(reportId);
          if (this.destroyed) return;
          if (error.status === 404) {
            this.unwatchActive(reportId);
            if (this.activeCount() === 0) {
              this.clearPoll();
            }
          }
        }
      });
      this.watchedSubs.set(reportId, sub);
    }
  }

  private handleTerminalTransition(updated: ReportStatusResponse): void {
    this.unwatchActive(updated.reportId);
    if (this.notifiedTerminalIds.has(updated.reportId)) return;
    this.notifiedTerminalIds.add(updated.reportId);
    if (updated.status === 'READY') {
      this.markReadyAttention(updated.reportId);
      this.messageService.add({
        severity: 'success',
        summary: 'Export ready',
        detail: this.readyDetail(updated),
        life: 6000
      });
    } else if (updated.status === 'FAILED') {
      this.messageService.add({
        severity: 'error',
        summary: 'Export failed',
        detail: updated.errorMessage || 'The report could not be generated.',
        life: 6000
      });
    }
  }

  private readyDetail(report: ReportStatusResponse): string {
    const formatLabel = report.format ? `${report.format.toUpperCase()} ` : '';
    return this.isViewingReports()
      ? `Your ${formatLabel}report is ready to download.`
      : `Your ${formatLabel}report is ready in Reports.`;
  }

  private isViewingReports(): boolean {
    return this.drawerOpen() || this.layout.view() === 'reports';
  }

  private watchActive(reportId: string): void {
    this.watchedActiveIds.update(set => {
      if (set.has(reportId)) return set;
      const next = new Set(set);
      next.add(reportId);
      return next;
    });
  }

  private unwatchActive(reportId: string): void {
    this.watchedActiveIds.update(set => {
      if (!set.has(reportId)) return set;
      const next = new Set(set);
      next.delete(reportId);
      return next;
    });
  }

  private markReadyAttention(reportId: string): void {
    if (this.isViewingReports()) return;
    this.readyAttentionIds.update(set => {
      if (set.has(reportId)) return set;
      const next = new Set(set);
      next.add(reportId);
      return next;
    });
  }

  private dismissReportAttention(reportId: string): void {
    this.readyAttentionIds.update(set => {
      if (!set.has(reportId)) return set;
      const next = new Set(set);
      next.delete(reportId);
      return next;
    });
    this.recentlyReadyIds.update(set => {
      if (!set.has(reportId)) return set;
      const next = new Set(set);
      next.delete(reportId);
      return next;
    });
  }

  private browserTimezone(): string {
    try {
      return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
    } catch {
      return 'UTC';
    }
  }

  private toastError(summary: string, error: HttpErrorResponse): void {
    this.messageService.add({
      severity: 'error',
      summary,
      detail: this.errorDetail(error),
      life: 6000
    });
  }

  private errorDetail(error: HttpErrorResponse): string {
    const body = error.error;
    if (body && typeof body === 'object') {
      return body.message || body.detail || `Request failed (${error.status})`;
    }
    return error.message || `Request failed (${error.status})`;
  }
}
