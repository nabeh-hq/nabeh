import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { HttpRequest, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MessageService, ToastMessageOptions } from 'primeng/api';
import { ReportService } from './report.service';
import { LayoutService } from './layout.service';
import { ReportCapabilities, ReportStatusResponse } from '../models/report.models';

describe('ReportService', () => {
  let service: ReportService;
  let layout: LayoutService;
  let messageService: MessageService;
  let httpMock: HttpTestingController;
  let toasts: ToastMessageOptions[];

  const capabilities: ReportCapabilities = {
    enabled: true,
    formats: ['csv', 'xlsx'],
    maxRows: 500_000,
    maxBytes: 134_217_728,
    anonymousAllowed: false,
    callerAllowed: true
  };

  const readyReport: ReportStatusResponse = {
    reportId: 'rep-1',
    question: 'Cairo revenue',
    format: 'xlsx',
    status: 'READY',
    progressStage: 'DONE',
    rowCount: 1200,
    byteSize: 204800,
    estimatedScanRows: 1200,
    createdAt: '2026-11-22T09:00:00Z',
    updatedAt: '2026-11-22T09:01:00Z',
    expiresAt: '2026-11-29T09:01:00Z',
    errorCode: null,
    errorMessage: null,
    statusUrl: '/nabeh/api/reports/rep-1',
    downloadUrl: '/nabeh/api/reports/rep-1/download',
    savedQueryId: 'sq-1',
    origin: 'SAVED'
  };

  const isListRequest = (req: HttpRequest<unknown>): boolean =>
    req.method === 'GET' && req.url.endsWith('/api/reports');

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), MessageService]
    });
    service = TestBed.inject(ReportService);
    layout = TestBed.inject(LayoutService);
    messageService = TestBed.inject(MessageService);
    httpMock = TestBed.inject(HttpTestingController);
    toasts = [];
    messageService.messageObserver.subscribe(msg => {
      if (Array.isArray(msg)) toasts.push(...msg);
      else toasts.push(msg);
    });
    layout.showChat('ask');
    service.capabilities.set(capabilities);
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('sends server-side filter, sort and page params and hydrates summary', fakeAsync(() => {
    service.page.set(1);
    service.size.set(10);
    service.savedQueryId.set('sq-1');
    service.sort.set('byteSize:desc');
    service.status.set('READY');
    service.origin.set('SAVED');
    service.format.set('xlsx');
    service.expiry.set('soon');
    service.minRows.set(100);
    service.maxRows.set(5000);
    service.minMb.set(1);
    service.setFilter('cairo');

    tick(250);

    const req = httpMock.expectOne(isListRequest);
    const params = req.request.params;
    expect(params.get('page')).toBe('0');
    expect(params.get('size')).toBe('10');
    expect(params.get('q')).toBe('cairo');
    expect(params.get('savedQueryId')).toBe('sq-1');
    expect(params.get('sort')).toBe('byteSize:desc');
    expect(params.get('status')).toBe('READY');
    expect(params.get('origin')).toBe('SAVED');
    expect(params.get('format')).toBe('xlsx');
    expect(params.get('expiry')).toBe('soon');
    expect(params.get('minRows')).toBe('100');
    expect(params.get('maxRows')).toBe('5000');
    expect(params.get('minBytes')).toBe('1048576');

    req.flush({
      items: [readyReport],
      nextCursor: null,
      page: 0,
      size: 10,
      total: 1,
      totalPages: 1,
      summary: {
        totalCount: 5,
        activeCount: 2,
        readyCount: 2,
        readyBytes: 300000,
        expiringSoonCount: 1,
        failedCount: 1
      }
    });

    // Even though filtered list has 0 active items, summary.activeCount preserves active polling count.
    expect(service.activeCount()).toBe(2);
    expect(service.total()).toBe(1);
    expect(service.summary()?.expiringSoonCount).toBe(1);

    // Cancel background poll before test exits.
    (service as unknown as { destroyed: boolean; clearPoll: () => void }).destroyed = true;
    (service as unknown as { clearPoll: () => void }).clearPoll();
  }));

  it('listForSavedQuery fetches linked runs without mutating main reports signals', () => {
    service.reports.set([]);
    let loadedItems: ReportStatusResponse[] = [];
    service.listForSavedQuery('sq-9', 4).subscribe(res => (loadedItems = res.items));

    const req = httpMock.expectOne(
      r => isListRequest(r) && r.params.get('savedQueryId') === 'sq-9' && r.params.get('size') === '4'
    );
    req.flush({ items: [readyReport], total: 1 });

    expect(loadedItems.length).toBe(1);
    expect(service.reports()).toEqual([]);
  });

  it('openInspector sets inspectorReportId and opens the view when closed without polluting filtered lists', () => {
    service.drawerOpen.set(false);
    service.openInspector('rep-1');

    expect(service.inspectorReportId()).toBe('rep-1');
    expect(service.highlightedId()).toBeNull();
    expect(service.drawerOpen()).toBeTrue();

    const req = httpMock.expectOne(isListRequest);
    req.flush({ items: [readyReport], total: 1 });

    // Switching filters clears any previously highlighted ID from showReport().
    service.highlightedId.set('rep-999');
    service.status.set('FAILED');
    service.applyFilterChange();
    expect(service.highlightedId()).toBeNull();

    const filteredReq = httpMock.expectOne(isListRequest);
    filteredReq.flush({ items: [], total: 0 });
    expect(service.reports()).toEqual([]);
  });

  it('notifies and counts session-ready reports while staying off Reports, and clears on visit', fakeAsync(() => {
    // Historical READY reports loaded at startup must not trigger attention badges.
    service.refresh();
    httpMock.expectOne(isListRequest).flush({ items: [readyReport], total: 1 });
    expect(service.readyAttentionCount()).toBe(0);

    // Queue two reports while on the Ask page.
    service.create('Top orders', 'csv', 'conv-1');
    const post1 = httpMock.expectOne(r => r.method === 'POST' && r.url.endsWith('/api/reports'));
    const queued1: ReportStatusResponse = {
      ...readyReport,
      reportId: 'rep-session-1',
      question: 'Top orders',
      format: 'csv',
      status: 'QUEUED',
      progressStage: 'QUEUED'
    };
    post1.flush(queued1, { status: 202, statusText: 'Accepted' });

    expect(service.drawerOpen()).toBeFalse();
    expect(service.readyAttentionCount()).toBe(0);
    expect(toasts.some(t => t.summary === 'Export queued')).toBeTrue();

    service.create('Top customers', 'xlsx', 'conv-1');
    const post2 = httpMock.expectOne(r => r.method === 'POST' && r.url.endsWith('/api/reports'));
    const queued2: ReportStatusResponse = {
      ...readyReport,
      reportId: 'rep-session-2',
      question: 'Top customers',
      format: 'xlsx',
      status: 'GENERATING',
      progressStage: 'STREAMING'
    };
    post2.flush(queued2, { status: 202, statusText: 'Accepted' });
    expect(service.readyAttentionCount()).toBe(0);

    // First poll: report 1 completes while report 2 is still generating.
    tick(1000);
    const poll1 = httpMock.expectOne(isListRequest);
    poll1.flush({
      items: [
        { ...queued2, status: 'GENERATING' },
        { ...queued1, status: 'READY', progressStage: 'DONE' },
        readyReport
      ],
      total: 3,
      summary: { totalCount: 3, activeCount: 1, readyCount: 2, readyBytes: 409600, expiringSoonCount: 0, failedCount: 0 }
    });

    expect(service.readyAttentionCount()).toBe(1);
    expect(toasts.filter(t => t.summary === 'Export ready').length).toBe(1);

    // Second poll: report 2 completes as well.
    tick(2000);
    const poll2 = httpMock.expectOne(isListRequest);
    poll2.flush({
      items: [
        { ...queued2, status: 'READY', progressStage: 'DONE' },
        { ...queued1, status: 'READY', progressStage: 'DONE' },
        readyReport
      ],
      total: 3,
      summary: { totalCount: 3, activeCount: 0, readyCount: 3, readyBytes: 614400, expiringSoonCount: 0, failedCount: 0 }
    });

    expect(service.readyAttentionCount()).toBe(2);
    expect(toasts.filter(t => t.summary === 'Export ready').length).toBe(2);

    // Opening Reports clears the rail badge and highlights the newly ready cards for this visit.
    service.openDrawer();
    expect(service.readyAttentionCount()).toBe(0);
    expect(service.isRecentlyReady('rep-session-1')).toBeTrue();
    expect(service.isRecentlyReady('rep-session-2')).toBeTrue();
    httpMock.expectOne(isListRequest).flush({ items: [readyReport], total: 1 });

    // Leaving Reports clears the per-visit highlights.
    service.closeDrawer();
    expect(service.isRecentlyReady('rep-session-1')).toBeFalse();
    expect(service.isRecentlyReady('rep-session-2')).toBeFalse();
  }));

  it('tracks watched active reports to completion even when Reports filters exclude them', fakeAsync(() => {
    service.status.set('FAILED');
    service.create('Revenue breakdown', 'xlsx');

    const post = httpMock.expectOne(r => r.method === 'POST' && r.url.endsWith('/api/reports'));
    const queued: ReportStatusResponse = {
      ...readyReport,
      reportId: 'rep-filtered-1',
      status: 'QUEUED',
      progressStage: 'QUEUED'
    };
    post.flush(queued, { status: 202, statusText: 'Accepted' });

    tick(1000);
    const listPoll = httpMock.expectOne(isListRequest);
    expect(listPoll.request.params.get('status')).toBe('FAILED');
    listPoll.flush({ items: [], total: 0 });

    // Missing from filtered list -> individually polled by reportId.
    const singlePoll = httpMock.expectOne(
      r => r.method === 'GET' && r.url.endsWith('/api/reports/rep-filtered-1')
    );
    singlePoll.flush({ ...queued, status: 'READY', progressStage: 'DONE' });

    expect(service.readyAttentionCount()).toBe(1);
    expect(service.activeCount()).toBe(0);
    expect(toasts.filter(t => t.summary === 'Export ready').length).toBe(1);
  }));

  it('toasts without incrementing readyAttentionCount when already viewing Reports', fakeAsync(() => {
    layout.showReports();
    service.drawerOpen.set(true);

    service.create('Live report', 'csv');
    const post = httpMock.expectOne(r => r.method === 'POST' && r.url.endsWith('/api/reports'));
    const queued: ReportStatusResponse = {
      ...readyReport,
      reportId: 'rep-in-view',
      status: 'QUEUED',
      progressStage: 'QUEUED'
    };
    post.flush(queued, { status: 202, statusText: 'Accepted' });

    tick(1000);
    httpMock.expectOne(isListRequest).flush({
      items: [{ ...queued, status: 'READY', progressStage: 'DONE' }],
      total: 1
    });

    expect(toasts.filter(t => t.summary === 'Export ready').length).toBe(1);
    expect(service.readyAttentionCount()).toBe(0);
  }));

  it('downloadInPlace negotiates Accept: application/json and handles STREAM without navigation', () => {
    const realCreate = document.createElement.bind(document);
    const anchor = realCreate('a');
    const clickSpy = spyOn(anchor, 'click');
    spyOn(document, 'createElement').and.callFake(((tag: string) =>
      tag.toLowerCase() === 'a' ? anchor : realCreate(tag)
    ) as typeof document.createElement);

    service.downloadInPlace(readyReport, true);

    const req = httpMock.expectOne(
      r => r.method === 'GET' && r.url.endsWith(`/api/reports/${readyReport.reportId}/download`)
    );
    expect(req.request.headers.get('Accept')).toBe('application/json');
    req.flush({ type: 'STREAM', url: `/nabeh/api/reports/${readyReport.reportId}/download` });

    expect(anchor.getAttribute('href')).toBe(`/nabeh/api/reports/${readyReport.reportId}/download`);
    expect(anchor.hasAttribute('download')).toBeTrue();
    expect(clickSpy).toHaveBeenCalled();
  });

  it('downloadInPlace opens PRE_SIGNED target in new tab on user click and hidden iframe on autoDownload', fakeAsync(() => {
    const openSpy = spyOn(window, 'open');

    service.downloadInPlace(readyReport, true);
    const userReq = httpMock.expectOne(
      r => r.method === 'GET' && r.url.endsWith(`/api/reports/${readyReport.reportId}/download`)
    );
    userReq.flush({ type: 'PRE_SIGNED', url: 'https://s3.example/presigned-click' });
    expect(openSpy).toHaveBeenCalledWith('https://s3.example/presigned-click', '_blank', 'noopener');

    service.downloadInPlace(readyReport, false);
    const autoReq = httpMock.expectOne(
      r => r.method === 'GET' && r.url.endsWith(`/api/reports/${readyReport.reportId}/download`)
    );
    autoReq.flush({ type: 'PRE_SIGNED', url: 'https://s3.example/presigned-auto' });

    const iframe = document.body.querySelector('iframe[src="https://s3.example/presigned-auto"]');
    expect(iframe).not.toBeNull();
    expect(openSpy).toHaveBeenCalledTimes(1);

    tick(60_000);
    expect(document.body.querySelector('iframe[src="https://s3.example/presigned-auto"]')).toBeNull();
  }));
});
