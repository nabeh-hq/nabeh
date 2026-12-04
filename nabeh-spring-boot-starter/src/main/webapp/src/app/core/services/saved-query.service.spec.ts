import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { HttpRequest, provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting
} from '@angular/common/http/testing';
import { MessageService, ToastMessageOptions } from 'primeng/api';
import {
  SavedQueryService,
  invalidSqlViolations
} from './saved-query.service';
import { ReportService } from './report.service';
import {
  SavedQuery,
  SavedQueryCapabilities
} from '../models/saved-query.models';
import { ReportStatusResponse } from '../models/report.models';

describe('SavedQueryService', () => {
  let service: SavedQueryService;
  let httpMock: HttpTestingController;
  let seenToasts: ToastMessageOptions[];

  const capabilities: SavedQueryCapabilities = {
    enabled: true,
    canSave: true,
    canRun: true,
    anonymous: false,
    scope: 'tenant',
    formats: ['csv', 'xlsx'],
    scheduling: true,
    reportTtlDays: 7
  };

  const favorite: SavedQuery = {
    savedQueryId: 'sq-1',
    name: 'Revenue by city',
    sql: 'SELECT city, SUM(amount) FROM orders GROUP BY city LIMIT 100',
    format: 'csv',
    createdAt: '2026-10-27T09:12:44Z',
    updatedAt: '2026-10-27T09:12:44Z',
    lastUsedAt: null,
    lastRunAt: null,
    lastReportId: null,
    lastRunBy: null,
    lastRunStatus: null,
    lastErrorCode: null,
    lastErrorMessage: null,
    scheduleCount: 0,
    sqlRedacted: false,
    mine: true,
    createdBy: 'alice',
    runnerIsCaller: false
  };

  const report: ReportStatusResponse = {
    reportId: 'rep-1',
    question: 'Revenue by city',
    format: 'csv',
    status: 'QUEUED',
    progressStage: 'QUEUED',
    rowCount: 0,
    byteSize: 0,
    estimatedScanRows: 0,
    createdAt: '2026-10-27T09:13:00Z',
    updatedAt: '2026-10-27T09:13:00Z',
    expiresAt: '2026-10-28T09:13:00Z',
    errorCode: null,
    errorMessage: null,
    statusUrl: '/nabeh/api/reports/rep-1',
    downloadUrl: null,
    savedQueryId: 'sq-1'
  };

  const isListRequest = (req: HttpRequest<unknown>): boolean =>
    req.method === 'GET' &&
    req.url.includes('/api/saved-queries') &&
    !req.url.includes('capabilities');

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        MessageService
      ]
    });
    service = TestBed.inject(SavedQueryService);
    httpMock = TestBed.inject(HttpTestingController);
    seenToasts = [];
    TestBed.inject(MessageService).messageObserver.subscribe(message => {
      if (Array.isArray(message)) {
        seenToasts.push(...message);
      } else {
        seenToasts.push(message);
      }
    });
    service.capabilities.set(capabilities);
  });

  const hasToast = (summary: string): boolean =>
    seenToasts.some(message => message.summary === summary);

  afterEach(() => {
    httpMock.verify();
  });

  it('loads capabilities', () => {
    service.capabilities.set(null);
    service.loadCapabilities();

    const req = httpMock.expectOne(request =>
      request.url.includes('/capabilities')
    );
    expect(req.request.method).toBe('GET');
    req.flush(capabilities);

    expect(service.capabilities()).toEqual(capabilities);
    expect(service.visible()).toBeTrue();
    expect(service.canSave()).toBeTrue();
    expect(service.canRun()).toBeTrue();
    expect(service.sharedDeployment()).toBeFalse();
  });

  it('hides saved queries when capabilities are unavailable (404)', () => {
    service.capabilities.set(null);
    service.loadCapabilities();

    httpMock
      .expectOne(request => request.url.includes('/capabilities'))
      .flush({ message: 'Not found' }, { status: 404, statusText: 'Not Found' });

    expect(service.capabilities()).toBeNull();
    expect(service.visible()).toBeFalse();
  });

  it('does not fetch the list before capabilities are known', () => {
    service.capabilities.set(null);
    service.refresh();

    httpMock.expectNone(isListRequest);
    expect(service.loading()).toBeFalse();
  });

  it('refresh sends the page size and server-side filter', () => {
    service.refresh();

    let req = httpMock.expectOne(isListRequest);
    expect(req.request.params.get('limit')).toBe('20');
    expect(req.request.params.get('q')).toBeNull();
    req.flush({ items: [favorite], nextCursor: 'cursor-1' });

    expect(service.items()).toEqual([favorite]);
    expect(service.nextCursor()).toBe('cursor-1');

    service.filter.set('revenue');
    service.refresh();

    req = httpMock.expectOne(isListRequest);
    expect(req.request.params.get('q')).toBe('revenue');
    req.flush({ items: [favorite], nextCursor: null });
  });

  it('debounces the filter by 250ms before querying the server', fakeAsync(() => {
    service.setFilter('rev');

    let pending = httpMock.match(isListRequest);
    expect(pending.length).toBe(0);

    tick(250);
    pending = httpMock.match(isListRequest);
    expect(pending.length).toBe(1);
    expect(pending[0].request.params.get('q')).toBe('rev');
    pending[0].flush({ items: [favorite], nextCursor: null });

    expect(service.filter()).toBe('rev');
    expect(service.items()).toEqual([favorite]);
  }));

  it('save posts the body, toasts, and refreshes the list', () => {
    let saved: SavedQuery | undefined;
    service
      .save({
        name: 'Revenue by city',
        sql: 'SELECT 1',
        stripTrailingLimit: true
      })
      .subscribe(query => (saved = query));

    const req = httpMock.expectOne(
      request =>
        request.method === 'POST' &&
        request.url.endsWith('/api/saved-queries')
    );
    expect(req.request.body).toEqual({
      name: 'Revenue by city',
      sql: 'SELECT 1',
      stripTrailingLimit: true
    });
    req.flush(favorite, { status: 201, statusText: 'Created' });

    expect(saved).toEqual(favorite);
    expect(hasToast('Query saved')).toBeTrue();

    const listReq = httpMock.expectOne(isListRequest);
    listReq.flush({ items: [favorite], nextCursor: null });
    expect(service.items()).toEqual([favorite]);
  });

  it('run adopts the report, keeps the user on Saved Queries, and toasts', () => {
    const reportService = TestBed.inject(ReportService);
    service.drawerOpen.set(true);
    service.run(favorite, 'xlsx');

    const runReq = httpMock.expectOne(request => request.url.includes('/run'));
    expect(runReq.request.method).toBe('POST');
    expect(runReq.request.body.format).toBe('xlsx');
    expect(typeof runReq.request.body.timezone).toBe('string');
    expect(runReq.request.headers.get('Idempotency-Key')).toBeTruthy();
    runReq.flush(report, { status: 202, statusText: 'Accepted' });

    expect(hasToast('Export queued')).toBeTrue();
    expect(
      reportService.reports().some(item => item.reportId === 'rep-1')
    ).toBeTrue();
    expect(reportService.drawerOpen()).toBeFalse();
    expect(service.drawerOpen()).toBeTrue();
    expect(reportService.readyAttentionCount()).toBe(0);

    // run() refreshes the favorites list without switching views.
    const pending = httpMock.match(() => true);
    expect(pending.length).toBe(1);
    for (const request of pending) {
      request.flush({ items: [favorite], nextCursor: null });
    }
    expect(reportService.reports().length).toBe(1);
  });

  it('run notifies and increments readyAttentionCount when the report finishes synchronously', () => {
    const reportService = TestBed.inject(ReportService);
    service.drawerOpen.set(true);
    service.run(favorite, 'csv');

    const runReq = httpMock.expectOne(request => request.url.includes('/run'));
    runReq.flush({ ...report, reportId: 'rep-sync', format: 'csv', status: 'READY', progressStage: 'DONE' });

    expect(hasToast('Export ready')).toBeTrue();
    expect(service.drawerOpen()).toBeTrue();
    expect(reportService.drawerOpen()).toBeFalse();
    expect(reportService.readyAttentionCount()).toBe(1);

    httpMock.expectOne(isListRequest).flush({ items: [favorite], nextCursor: null });
  });

  it('opening the Saved drawer dismisses the Reports drawer', () => {
    const reportService = TestBed.inject(ReportService);
    reportService.drawerOpen.set(true);

    service.openDrawer();

    expect(reportService.drawerOpen()).toBeFalse();
    expect(service.drawerOpen()).toBeTrue();
    httpMock.expectOne(isListRequest).flush({ items: [favorite], nextCursor: null });
  });

  it('a pinned favorite that no longer exists falls back to the list', () => {
    service.openDrawer('sq-gone');

    const pinned = httpMock.expectOne(
      request => isListRequest(request) && request.params.get('id') === 'sq-gone'
    );
    pinned.flush(
      { message: 'Saved query not found' },
      { status: 404, statusText: 'Not Found' }
    );

    expect(service.notFoundId()).toBe('sq-gone');
    expect(service.pinnedId()).toBeNull();

    const fallback = httpMock.expectOne(isListRequest);
    fallback.flush({ items: [favorite], nextCursor: null });

    expect(service.items()).toEqual([favorite]);
  });

  it('remove deletes and drops the item locally', () => {
    service.items.set([favorite]);
    service.remove(favorite.savedQueryId).subscribe();

    const req = httpMock.expectOne(
      request =>
        request.method === 'DELETE' &&
        request.url.includes('/api/saved-queries/sq-1')
    );
    req.flush(null, { status: 204, statusText: 'No Content' });

    expect(service.items()).toEqual([]);
    expect(hasToast('Saved query removed')).toBeTrue();
  });

  it('invalidSqlViolations extracts violations from a 422 ProblemDetail', () => {
    const violation = {
      code: 'COLUMN_DENIED',
      message: 'A column denied by policy is referenced',
      offendingToken: null
    };
    const error = {
      status: 422,
      error: { code: 'INVALID_SQL', violations: [violation] }
    };

    expect(invalidSqlViolations(error)).toEqual([violation]);
    expect(invalidSqlViolations({ status: 500, error: 'boom' })).toEqual([]);
    expect(invalidSqlViolations(null)).toEqual([]);
  });

  it('debounces preview and patches a five-field cron', fakeAsync(() => {
    const seen: { preview: { cron?: string | null } | null }[] = [];
    service.schedulePreviews.subscribe(value => seen.push(value));

    service.queueSchedulePreview({
      enabled: true,
      timezone: 'Africa/Cairo',
      preset: 'WEEKDAYS',
      time: '08:00'
    });
    service.queueSchedulePreview({
      enabled: true,
      timezone: 'UTC',
      cron: '0 8 * * MON-FRI'
    });

    tick(299);
    httpMock.expectNone(request => request.url.includes('/schedule/preview'));
    tick(1);

    const preview = httpMock.expectOne(request =>
      request.url.includes('/schedule/preview')
    );
    expect(preview.request.method).toBe('POST');
    expect(preview.request.body.cron).toBe('0 8 * * MON-FRI');
    expect(preview.request.body.cron.split(/\s+/)).toHaveSize(5);
    preview.flush({
      cron: '0 8 * * MON-FRI',
      timezone: 'UTC',
      summary: 'Weekdays at 08:00',
      nextFireAt: '2026-11-02T06:00:00Z'
    });
    expect(seen.length).toBe(1);
  }));

  it('sends server-side filters, sort, pagination and hydrates creators and attentionCount', () => {
    service.page.set(1);
    service.size.set(10);
    service.ownership.set('mine');
    service.sort.set('name:asc');
    service.createdPreset.set('7d');
    service.updatedPreset.set('24h');
    service.lastRunPreset.set('30d');
    service.format.set('xlsx');
    service.creator.set('alice');
    service.scheduled.set('yes');
    service.runStatus.set('FAILED');
    service.redacted.set('visible');
    service.filter.set('cairo');

    expect(service.activeFilterCount()).toBe(9);
    service.refresh();

    const req = httpMock.expectOne(isListRequest);
    const params = req.request.params;
    expect(params.get('page')).toBe('1');
    expect(params.get('size')).toBe('10');
    expect(params.get('limit')).toBe('10');
    expect(params.get('q')).toBe('cairo');
    expect(params.get('mine')).toBe('true');
    expect(params.get('sort')).toBe('name:asc');
    expect(params.get('createdFrom')).toBeTruthy();
    expect(params.get('updatedFrom')).toBeTruthy();
    expect(params.get('lastRunFrom')).toBeTruthy();
    expect(params.get('format')).toBe('xlsx');
    expect(params.get('creator')).toBe('alice');
    expect(params.get('scheduled')).toBe('true');
    expect(params.get('lastRunStatus')).toBe('FAILED');
    expect(params.get('sqlRedacted')).toBe('false');

    req.flush({
      items: [favorite],
      nextCursor: null,
      page: 1,
      size: 10,
      total: 15,
      totalPages: 2,
      creators: ['alice', 'bob'],
      attentionCount: 3
    });

    expect(service.total()).toBe(15);
    expect(service.totalPages()).toBe(2);
    expect(service.creators()).toEqual(['alice', 'bob']);
    expect(service.attentionCount()).toBe(3);

    service.resetFilters();
    expect(service.activeFilterCount()).toBe(0);
    const resetReq = httpMock.expectOne(isListRequest);
    expect(resetReq.request.params.get('page')).toBe('0');
    expect(resetReq.request.params.get('format')).toBeNull();
    expect(resetReq.request.params.get('mine')).toBeNull();
    expect(resetReq.request.params.get('updatedFrom')).toBeNull();
    expect(resetReq.request.params.get('lastRunFrom')).toBeNull();
    resetReq.flush({ items: [favorite], total: 1 });
  });

  it('omits inverted custom date ranges from list requests', () => {
    service.createdFrom.set('2026-11-22T12:00');
    service.createdTo.set('2026-11-20T08:00');
    service.refresh();

    const req = httpMock.expectOne(isListRequest);
    expect(req.request.params.get('createdFrom')).toBeNull();
    expect(req.request.params.get('createdTo')).toBeNull();
    req.flush({ items: [favorite], total: 1 });
  });

  it('refreshes when capabilities resolve while drawerOpen is already true', () => {
    service.capabilities.set(null);
    service.openDrawer();
    httpMock.expectNone(isListRequest);

    service.loadCapabilities();
    httpMock.expectOne(request => request.url.includes('/capabilities')).flush(capabilities);

    const listReq = httpMock.expectOne(isListRequest);
    listReq.flush({ items: [favorite], total: 1 });
    expect(service.items()).toEqual([favorite]);
  });

  it('steps back a page and refreshes when deleting the last item on page > 0', () => {
    service.page.set(1);
    service.size.set(10);
    service.total.set(11);
    service.items.set([favorite]);

    service.remove(favorite.savedQueryId).subscribe();
    httpMock
      .expectOne(r => r.method === 'DELETE' && r.url.includes('/api/saved-queries/sq-1'))
      .flush(null, { status: 204, statusText: 'No Content' });

    expect(service.page()).toBe(0);
    const prevPageReq = httpMock.expectOne(r => isListRequest(r) && r.params.get('page') === '0');
    prevPageReq.flush({ items: [favorite], total: 10, page: 0, size: 10, totalPages: 1 });
  });
});
