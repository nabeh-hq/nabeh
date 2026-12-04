import { Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { MessageService } from 'primeng/api';
import { Observable, Subject, Subscription, catchError, debounceTime, map, of, switchMap, tap } from 'rxjs';
import { ApiService } from './api.service';
import { ReportService } from './report.service';
import { ReportFormat, ReportStatusResponse, isActiveReport } from '../models/report.models';
import {
  SavedQuery,
  SavedQueryCapabilities,
  SavedQueryListResponse,
  SavedQueryPatchRequest,
  SavedQueryRunRequest,
  SavedQuerySaveRequest,
  SavedQuerySort,
  SavedQueryViolation,
  SchedulePreview,
  ScheduleRequest,
  TimePreset,
  needsAttention
} from '../models/saved-query.models';
import { isDateRangeInvalid, localDateTimeToIso, presetCutoffIso } from '../../shared/utils/date-range';

const LIST_PAGE_SIZE = 20;
const FILTER_DEBOUNCE_MS = 250;
const PREVIEW_DEBOUNCE_MS = 300;

/**
 * Saved-query favorites client (§9): capability flags drive which actions
 * render, the drawer list is server-filtered (`q` is never local), and a run
 * hands its report to {@link ReportService} instead of duplicating polling.
 */
@Injectable({
  providedIn: 'root'
})
export class SavedQueryService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);
  private readonly messageService = inject(MessageService);
  private readonly reportService = inject(ReportService);

  readonly capabilities = signal<SavedQueryCapabilities | null>(null);
  readonly items = signal<SavedQuery[]>([]);
  readonly loading = signal(false);
  readonly loadError = signal(false);
  readonly drawerOpen = signal(false);
  readonly nextCursor = signal<string | null>(null);
  readonly page = signal(0);
  readonly size = signal(LIST_PAGE_SIZE);
  readonly total = signal(0);
  readonly totalPages = signal(0);
  readonly creators = signal<string[]>([]);
  readonly attentionCount = signal(0);

  readonly filter = signal('');
  readonly ownership = signal<'all' | 'mine'>('all');
  readonly sort = signal<SavedQuerySort>('lastUsedAt:desc');
  readonly createdPreset = signal<TimePreset>('all');
  readonly createdFrom = signal('');
  readonly createdTo = signal('');
  readonly format = signal<'all' | ReportFormat>('all');
  readonly creator = signal('all');
  readonly scheduled = signal<'all' | 'yes' | 'no'>('all');
  readonly runStatus = signal('all');
  readonly redacted = signal<'all' | 'visible' | 'redacted'>('all');
  readonly updatedPreset = signal<TimePreset>('all');
  readonly updatedFrom = signal('');
  readonly updatedTo = signal('');
  readonly lastRunPreset = signal<TimePreset>('all');
  readonly lastRunFrom = signal('');
  readonly lastRunTo = signal('');

  /** Pinned favorite from the Reports backlink (`?id=`, independent of `q`). */
  readonly pinnedId = signal<string | null>(null);
  /** Set when a pinned favorite no longer exists (§9.5). */
  readonly notFoundId = signal<string | null>(null);

  readonly visible = computed(() => this.capabilities()?.enabled === true);
  readonly scheduling = computed(() => this.capabilities()?.scheduling === true);
  readonly canSave = computed(() => this.capabilities()?.canSave === true);
  readonly canRun = computed(() => this.capabilities()?.canRun === true);
  readonly sharedDeployment = computed(
    () => this.capabilities()?.scope === 'deployment'
  );
  readonly createdActive = computed(
    () => this.createdPreset() !== 'all' || Boolean(this.createdFrom() || this.createdTo())
  );
  readonly updatedActive = computed(
    () => this.updatedPreset() !== 'all' || Boolean(this.updatedFrom() || this.updatedTo())
  );
  readonly lastRunActive = computed(
    () => this.lastRunPreset() !== 'all' || Boolean(this.lastRunFrom() || this.lastRunTo())
  );
  readonly activeFilterCount = computed(() => {
    let count = 0;
    if (this.ownership() === 'mine') count++;
    if (this.creator() !== 'all') count++;
    if (this.format() !== 'all') count++;
    if (this.scheduled() !== 'all') count++;
    if (this.runStatus() !== 'all') count++;
    if (this.redacted() !== 'all') count++;
    if (this.createdActive()) count++;
    if (this.updatedActive()) count++;
    if (this.lastRunActive()) count++;
    return count;
  });

  private filterTimer: ReturnType<typeof setTimeout> | null = null;
  private listSub: Subscription | null = null;
  private readonly previewRequests = new Subject<ScheduleRequest>();

  /**
   * One HTTP preview per quiet 300 ms. The dialog subscribes; a later edit
   * cancels the in-flight call.
   */
  readonly schedulePreviews: Observable<{
    preview: SchedulePreview | null;
    error: string | null;
  }> = this.previewRequests.pipe(
    debounceTime(PREVIEW_DEBOUNCE_MS),
    switchMap(request =>
      this.http
        .post<SchedulePreview>(`${this.api.savedQueriesUrl}/schedule/preview`, request)
        .pipe(
          map(preview => ({ preview, error: null })),
          catchError((error: HttpErrorResponse) =>
            of({ preview: null, error: requestErrorDetail(error) })
          )
        )
    )
  );

  /** §9.1: capabilities decide whether the star, dialogs, and run buttons exist. */
  loadCapabilities(): void {
    this.http
      .get<SavedQueryCapabilities>(this.api.savedQueryCapabilitiesUrl)
      .subscribe({
        next: capabilities => {
          this.capabilities.set(capabilities);
          if (capabilities.enabled && this.drawerOpen()) {
            this.refresh();
          }
        },
        error: (error: HttpErrorResponse) => {
          if (error.status !== 404) {
            // Not fatal: without capabilities the UI simply hides saved queries.
            console.warn('Saved-query capabilities unavailable:', error.message);
          }
          this.capabilities.set(null);
        }
      });
  }

  refresh(): void {
    if (!this.visible()) return;

    this.listSub?.unsubscribe();
    const pinned = this.pinnedId();
    const params = this.buildListParams(pinned);

    this.loading.set(true);
    this.loadError.set(false);
    this.listSub = this.http
      .get<SavedQueryListResponse>(this.api.savedQueriesUrl, { params })
      .subscribe({
        next: response => {
          const total = response.total ?? response.items.length;
          if (!pinned && response.items.length === 0 && this.page() > 0 && total > 0) {
            const last = Math.max(0, Math.ceil(total / this.size()) - 1);
            this.page.set(Math.min(this.page() - 1, last));
            this.refresh();
            return;
          }
          this.loading.set(false);
          this.items.set(response.items);
          this.nextCursor.set(response.nextCursor ?? null);
          this.total.set(total);
          this.totalPages.set(response.totalPages ?? (total === 0 ? 0 : Math.ceil(total / this.size())));
          if (response.creators) this.creators.set(response.creators);
          if (typeof response.attentionCount === 'number') {
            this.attentionCount.set(response.attentionCount);
          }
        },
        error: (error: HttpErrorResponse) => {
          this.loading.set(false);
          if (pinned && error.status === 404) {
            // The favorite was deleted: keep the report's snapshot, tell the
            // page, then fall back to the normal list (§9.5).
            this.notFoundId.set(pinned);
            this.pinnedId.set(null);
            this.refresh();
            return;
          }
          this.loadError.set(true);
        }
      });
  }

  loadMore(): void {
    const cursor = this.nextCursor();
    if (!cursor || this.loading() || this.pinnedId()) return;

    const params = this.buildListParams(null, cursor);

    this.loading.set(true);
    this.http
      .get<SavedQueryListResponse>(this.api.savedQueriesUrl, { params })
      .subscribe({
        next: response => {
          this.loading.set(false);
          this.items.update(items => [...items, ...response.items]);
          this.nextCursor.set(response.nextCursor ?? null);
        },
        error: () => {
          this.loading.set(false);
          this.loadError.set(true);
        }
      });
  }

  /** §9.2: instant input, server-side match, debounced to 250ms. */
  setFilter(query: string): void {
    this.filter.set(query);
    if (this.filterTimer) clearTimeout(this.filterTimer);
    this.filterTimer = setTimeout(() => {
      this.filterTimer = null;
      this.pinnedId.set(null);
      this.notFoundId.set(null);
      this.page.set(0);
      this.refresh();
    }, FILTER_DEBOUNCE_MS);
  }

  applyFilterChange(): void {
    this.pinnedId.set(null);
    this.notFoundId.set(null);
    this.page.set(0);
    this.refresh();
  }

  resetFilters(): void {
    if (this.filterTimer) {
      clearTimeout(this.filterTimer);
      this.filterTimer = null;
    }
    this.filter.set('');
    this.ownership.set('all');
    this.createdPreset.set('all');
    this.createdFrom.set('');
    this.createdTo.set('');
    this.format.set('all');
    this.creator.set('all');
    this.scheduled.set('all');
    this.runStatus.set('all');
    this.redacted.set('all');
    this.updatedPreset.set('all');
    this.updatedFrom.set('');
    this.updatedTo.set('');
    this.lastRunPreset.set('all');
    this.lastRunFrom.set('');
    this.lastRunTo.set('');
    this.pinnedId.set(null);
    this.notFoundId.set(null);
    this.page.set(0);
    this.refresh();
  }

  private buildListParams(pinned: string | null, cursor?: string): Record<string, string> {
    const params: Record<string, string> = {
      limit: String(this.size()),
      page: String(this.page()),
      size: String(this.size())
    };
    const query = this.filter().trim();
    if (query) params['q'] = query;
    if (pinned) {
      params['id'] = pinned;
      return params;
    }
    if (cursor) params['cursor'] = cursor;

    if (this.ownership() === 'mine') params['mine'] = 'true';

    const sort = this.sort();
    if (sort !== 'lastUsedAt:desc') params['sort'] = sort;

    if (!isDateRangeInvalid(this.createdFrom(), this.createdTo())) {
      const createdFrom = this.createdFrom()
        ? localDateTimeToIso(this.createdFrom())
        : presetCutoffIso(this.createdPreset());
      const createdTo = localDateTimeToIso(this.createdTo());
      if (createdFrom) params['createdFrom'] = createdFrom;
      if (createdTo) params['createdTo'] = createdTo;
    }

    if (this.format() !== 'all') params['format'] = this.format();
    if (this.creator() !== 'all') params['creator'] = this.creator();
    if (this.scheduled() !== 'all') {
      params['scheduled'] = this.scheduled() === 'yes' ? 'true' : 'false';
    }
    if (this.runStatus() === 'ATTENTION') {
      params['needsAttention'] = 'true';
    } else if (this.runStatus() !== 'all') {
      params['lastRunStatus'] = this.runStatus();
    }
    if (this.redacted() !== 'all') {
      params['sqlRedacted'] = this.redacted() === 'redacted' ? 'true' : 'false';
    }

    if (!isDateRangeInvalid(this.updatedFrom(), this.updatedTo())) {
      const updatedFrom = this.updatedFrom()
        ? localDateTimeToIso(this.updatedFrom())
        : presetCutoffIso(this.updatedPreset());
      const updatedTo = localDateTimeToIso(this.updatedTo());
      if (updatedFrom) params['updatedFrom'] = updatedFrom;
      if (updatedTo) params['updatedTo'] = updatedTo;
    }

    if (!isDateRangeInvalid(this.lastRunFrom(), this.lastRunTo())) {
      const lastRunFrom = this.lastRunFrom()
        ? localDateTimeToIso(this.lastRunFrom())
        : presetCutoffIso(this.lastRunPreset());
      const lastRunTo = localDateTimeToIso(this.lastRunTo());
      if (lastRunFrom) params['lastRunFrom'] = lastRunFrom;
      if (lastRunTo) params['lastRunTo'] = lastRunTo;
    }

    return params;
  }

  /** Debounced. The latest body wins; the PATCH body is not built here. */
  queueSchedulePreview(request: ScheduleRequest): void {
    this.previewRequests.next(request);
  }

  save(request: SavedQuerySaveRequest): Observable<SavedQuery> {
    return this.http
      .post<SavedQuery>(this.api.savedQueriesUrl, request)
      .pipe(
        tap(query => {
          this.messageService.add({
            severity: 'success',
            summary: 'Query saved',
            detail: `“${query.name}” is in your saved queries.`,
            life: 4000
          });
          this.refresh();
        })
      );
  }

  edit(id: string, request: SavedQueryPatchRequest): Observable<SavedQuery> {
    return this.http
      .patch<SavedQuery>(this.api.savedQueryUrl(id), request)
      .pipe(
        tap(query => {
          this.messageService.add({
            severity: 'success',
            summary: 'Saved query updated',
            detail: `“${query.name}” now runs the new statement.`,
            life: 4000
          });
          this.refresh();
        })
      );
  }

  remove(id: string): Observable<void> {
    return this.http.delete<void>(this.api.savedQueryUrl(id)).pipe(
      tap({
        next: () => {
          this.messageService.add({
            severity: 'success',
            summary: 'Saved query removed',
            life: 3000
          });
          const removed = this.items().find(item => item.savedQueryId === id);
          const nextTotal = Math.max(0, this.total() - 1);
          this.items.update(items =>
            items.filter(item => item.savedQueryId !== id)
          );
          this.total.set(nextTotal);
          this.totalPages.set(nextTotal === 0 ? 0 : Math.ceil(nextTotal / this.size()));
          if (removed && needsAttention(removed)) {
            this.attentionCount.update(c => Math.max(0, c - 1));
          }
          this.nextCursor.set(null);
          const emptyMidPage = this.items().length === 0 && this.page() > 0 && nextTotal > 0;
          const hasMoreItemsAfterWindow = nextTotal > this.page() * this.size() + this.items().length;
          if (emptyMidPage) {
            const lastPage = Math.max(0, Math.ceil(nextTotal / this.size()) - 1);
            this.page.set(Math.min(this.page() - 1, lastPage));
            this.refresh();
          } else if (hasMoreItemsAfterWindow) {
            this.refresh();
          }
        },
        error: (error: HttpErrorResponse) =>
          this.messageService.add({
            severity: 'error',
            summary: 'Delete failed',
            detail: this.errorDetail(error),
            life: 6000
          })
      })
    );
  }

  /**
   * §9.3: run admits through the report queue; on 202 the report joins
   * ReportService's background polling so the user stays on Saved Queries,
   * sees the queued toast, and is notified via toast + the Reports rail badge
   * once the file is ready.
   */
  run(query: SavedQuery, format: ReportFormat): void {
    const request: SavedQueryRunRequest = {
      format,
      timezone: this.browserTimezone()
    };
    this.http
      .post<ReportStatusResponse>(this.api.savedQueryRunUrl(query.savedQueryId), request, {
        headers: { 'Idempotency-Key': this.newIdempotencyKey() }
      })
      .subscribe({
        next: report => {
          const active = isActiveReport(report);
          const formatLabel = report.format ? `${report.format.toUpperCase()} ` : '';
          this.messageService.add({
            severity: 'success',
            summary: active ? 'Export queued' : 'Export ready',
            detail: active
              ? "We'll notify you when it's ready."
              : `Your ${formatLabel}report is ready in Reports.`,
            life: active ? 4000 : 6000
          });
          this.reportService.adopt(report);
          this.refresh();
        },
        error: (error: HttpErrorResponse) =>
          this.messageService.add({
            severity: 'error',
            summary: 'Run failed',
            detail: this.errorDetail(error),
            life: 6000
          })
      });
  }

  openDrawer(pinnedId?: string): void {
    // Only one right-hand drawer is visible at a time; opening Saved supersedes
    // Reports (the Reports backlink relies on this hand-off).
    this.reportService.closeDrawer();
    this.drawerOpen.set(true);
    this.pinnedId.set(pinnedId ?? null);
    this.notFoundId.set(null);
    this.refresh();
  }

  toggleDrawer(): void {
    if (this.drawerOpen()) {
      this.closeDrawer();
      return;
    }
    this.openDrawer();
  }

  closeDrawer(): void {
    this.drawerOpen.set(false);
    this.pinnedId.set(null);
    this.notFoundId.set(null);
    if (this.filterTimer) {
      clearTimeout(this.filterTimer);
      this.filterTimer = null;
    }
  }

  clearNotFound(): void {
    this.notFoundId.set(null);
  }

  private browserTimezone(): string {
    try {
      return Intl.DateTimeFormat().resolvedOptions().timeZone;
    } catch {
      return 'UTC';
    }
  }

  /** One key per click: a retried POST replays the same admitted report. */
  private newIdempotencyKey(): string {
    if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) {
      return crypto.randomUUID();
    }
    return `sq-${Date.now()}-${Math.random().toString(36).slice(2)}`;
  }

  private errorDetail(error: HttpErrorResponse): string {
    const body = error.error;
    if (body && typeof body === 'object' && typeof body.message === 'string') {
      return body.message;
    }
    switch (error.status) {
      case 0:
        return 'Nabeh is unreachable. Check your connection and retry.';
      case 401:
        return 'Your session is invalid. Reload the page and sign in again.';
      case 403:
        return 'You cannot run this saved query.';
      case 404:
        return 'This saved query no longer exists.';
      case 409:
        return 'Another saved query already uses this exact SQL.';
      case 422:
        return 'The SQL failed security validation.';
      case 429:
        return 'Too many active exports. Wait a moment and try again.';
      case 503:
        return 'Export execution is temporarily unavailable. Try again shortly.';
      default:
        return `Export failed (${error.status || 'network error'}).`;
    }
  }
}

/** Extracts inline violations from a 422 INVALID_SQL ProblemDetail (§9.4). */
export function invalidSqlViolations(error: unknown): SavedQueryViolation[] {
  const body = (error as HttpErrorResponse | null)?.error;
  if (
    body &&
    typeof body === 'object' &&
    body.code === 'INVALID_SQL' &&
    Array.isArray(body.violations)
  ) {
    return body.violations as SavedQueryViolation[];
  }
  return [];
}

/** Fallback detail for a save/edit failure the dialogs show under the field. */
export function requestErrorDetail(error: unknown): string {
  const body = (error as HttpErrorResponse | null)?.error;
  if (body && typeof body === 'object' && typeof body.message === 'string') {
    return body.message;
  }
  const status = (error as HttpErrorResponse | null)?.status;
  if (status === 409) return 'Another saved query already uses this exact SQL.';
  if (status === 413 || status === 400) return 'The request was rejected.';
  return 'The request failed. Retry in a moment.';
}
