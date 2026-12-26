import { ComponentFixture, DeferBlockBehavior, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { provideTransloco, TranslocoService } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { MessageService } from 'primeng/api';
import { AssistantMessageComponent } from './assistant-message.component';
import { ScheduleDialogComponent } from '../schedule-dialog/schedule-dialog.component';
import { ChatMessage } from '../../core/models/nabeh.models';
import { SavedQuery, Schedule } from '../../core/models/saved-query.models';
import { ChatService } from '../../core/services/chat.service';
import { ApiService } from '../../core/services/api.service';
import { ReportService } from '../../core/services/report.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { SchemaService } from '../../core/services/schema.service';

describe('AssistantMessageComponent Save and Schedule default titles', () => {
  let fixture: ComponentFixture<AssistantMessageComponent>;
  let component: AssistantMessageComponent;
  let api: ApiService;
  let chatService: ChatService;
  let savedQueryService: SavedQueryService;
  let httpMock: HttpTestingController;

  const baseMessage: ChatMessage = {
    id: 'assist-1',
    role: 'assistant',
    questionForFeedback: 'Show revenue by city for Q4',
    timestamp: new Date('2026-11-25T10:00:00Z'),
    result: {
      sql: 'SELECT city, SUM(amount) AS revenue FROM orders GROUP BY city LIMIT 50',
      explanation: 'Sums order amounts grouped by city.',
      answer: 'Cairo leads revenue in Q4.',
      columns: [{ name: 'city' }, { name: 'revenue' }],
      rows: [{ city: 'Cairo', revenue: 1200 }],
      rowCount: 1
    }
  };

  const savedQuery: SavedQuery = {
    savedQueryId: 'sq-1',
    name: 'Revenue by City Q4',
    sql: 'SELECT city, SUM(amount) AS revenue FROM orders GROUP BY city',
    format: 'csv',
    createdAt: '2026-11-25T10:00:00Z',
    updatedAt: '2026-11-25T10:00:00Z',
    lastUsedAt: '2026-11-25T10:00:00Z',
    lastRunAt: null,
    lastReportId: null,
    lastRunBy: null,
    lastRunStatus: null,
    lastErrorCode: null,
    lastErrorMessage: null,
    scheduleCount: 0,
    sqlRedacted: false,
    mine: true,
    createdBy: 'admin',
    runnerIsCaller: true
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AssistantMessageComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideAnimationsAsync(),
        provideTransloco({ config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' } }),
        provideTranslocoMessageformat(),
        MessageService
      ]
    }).compileComponents();

    const transloco = TestBed.inject(TranslocoService);
    const enCatalog = await (await fetch('/i18n/en.json')).json();
    const arCatalog = await (await fetch('/i18n/ar.json')).json();
    transloco.setTranslation(enCatalog, 'en');
    transloco.setTranslation(arCatalog, 'ar');

    api = TestBed.inject(ApiService);
    chatService = TestBed.inject(ChatService);
    savedQueryService = TestBed.inject(SavedQueryService);
    httpMock = TestBed.inject(HttpTestingController);

    savedQueryService.capabilities.set({
      enabled: true,
      canSave: true,
      canRun: true,
      anonymous: false,
      scope: 'deployment',
      formats: ['csv', 'xlsx'],
      scheduling: true,
      reportTtlDays: 7
    });

    fixture = TestBed.createComponent(AssistantMessageComponent);
    component = fixture.componentInstance;
    component.message = baseMessage;
    fixture.detectChanges();
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('defaults Save query dialog name to the server chat title (including titles over 60 chars)', () => {
    const longTitle = 'Quarterly Regional Revenue Breakdown by City and Fulfillment Channel (Q4)';
    chatService.serverTitle.set(longTitle);

    component.save();

    expect(component.sqlCard?.saveDialogVisible()).toBeTrue();
    expect(component.sqlCard?.saveName).toBe(longTitle);
  });

  it('defaults Save query dialog name to the first user message when serverTitle is absent', () => {
    chatService.serverTitle.set(null);
    chatService.messages.set([
      { id: 'u1', role: 'user', text: 'Monthly revenue by city across regions', timestamp: new Date() }
    ]);

    component.save();

    expect(component.sqlCard?.saveName).toBe('Monthly revenue by city across regions');
    expect(component.sqlCard?.saveName).toBe(chatService.conversationTitle());
  });

  it('falls back to explanation when there is no chat title', () => {
    chatService.serverTitle.set(null);
    chatService.messages.set([chatService.createWelcomeMessage()]);

    component.save();

    expect(chatService.conversationTitle()).toBe('New chat');
    expect(component.sqlCard?.saveName).toBe('Sums order amounts grouped by city.');
  });

  it('defaults both Save and Schedule dialog names to the chat title and keeps it after schedule preview loads', fakeAsync(() => {
    chatService.serverTitle.set('Revenue by City Q4');

    component.schedule();
    expect(component.sqlCard?.saveDialogVisible()).toBeTrue();
    expect(component.sqlCard?.saveName).toBe('Revenue by City Q4');

    component.onSaved(savedQuery);
    fixture.detectChanges();

    const scheduleDialog = fixture.debugElement
      .query(By.directive(ScheduleDialogComponent))
      .componentInstance as ScheduleDialogComponent;

    expect(component.scheduleVisible()).toBeTrue();
    expect(scheduleDialog.name).toBe('Revenue by City Q4');

    tick(350);
    const previewReq = httpMock.expectOne(`${api.savedQueriesUrl}/schedule/preview`);
    previewReq.flush({
      kind: 'RECURRING',
      cron: '0 8 * * MON-FRI',
      runAt: null,
      timezone: 'UTC',
      summary: 'Weekdays at 08:00 UTC',
      nextFireAt: '2026-11-26T08:00:00Z'
    });
    tick();

    expect(scheduleDialog.preview()?.summary).toBe('Weekdays at 08:00 UTC');
    expect(scheduleDialog.name).toBe('Revenue by City Q4');
  }));
});

describe('ScheduleDialogComponent default name behavior', () => {
  let api: ApiService;
  let savedQueryService: SavedQueryService;
  let httpMock: HttpTestingController;

  const savedQuery: SavedQuery = {
    savedQueryId: 'sq-1',
    name: 'Revenue by City Q4',
    sql: 'SELECT city, SUM(amount) AS revenue FROM orders GROUP BY city',
    format: 'csv',
    createdAt: '2026-11-25T10:00:00Z',
    updatedAt: '2026-11-25T10:00:00Z',
    lastUsedAt: '2026-11-25T10:00:00Z',
    lastRunAt: null,
    lastReportId: null,
    lastRunBy: null,
    lastRunStatus: null,
    lastErrorCode: null,
    lastErrorMessage: null,
    scheduleCount: 0,
    sqlRedacted: false,
    mine: true,
    createdBy: 'admin',
    runnerIsCaller: true
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ScheduleDialogComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideAnimationsAsync(),
        provideTransloco({ config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' } }),
        provideTranslocoMessageformat(),
        MessageService
      ]
    }).compileComponents();

    const transloco = TestBed.inject(TranslocoService);
    const enCatalog = await (await fetch('/i18n/en.json')).json();
    const arCatalog = await (await fetch('/i18n/ar.json')).json();
    transloco.setTranslation(enCatalog, 'en');
    transloco.setTranslation(arCatalog, 'ar');

    api = TestBed.inject(ApiService);
    savedQueryService = TestBed.inject(SavedQueryService);
    httpMock = TestBed.inject(HttpTestingController);
    savedQueryService.capabilities.set({
      enabled: true,
      canSave: true,
      canRun: true,
      anonymous: false,
      scope: 'deployment',
      formats: ['csv', 'xlsx'],
      scheduling: true,
      reportTtlDays: 7
    });
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('keeps preview summary default when defaultName is not provided and preserves existing schedule name on edit', fakeAsync(() => {
    const dialogFixture = TestBed.createComponent(ScheduleDialogComponent);
    const dialog = dialogFixture.componentInstance;

    dialogFixture.componentRef.setInput('query', savedQuery);
    dialogFixture.componentRef.setInput('visible', true);
    dialogFixture.detectChanges();

    tick(350);
    const createPreviewReq = httpMock.expectOne(`${api.savedQueriesUrl}/schedule/preview`);
    createPreviewReq.flush({
      kind: 'RECURRING',
      cron: '0 8 * * MON-FRI',
      runAt: null,
      timezone: 'UTC',
      summary: 'Weekdays at 08:00 UTC',
      nextFireAt: '2026-11-26T08:00:00Z'
    });
    tick();

    expect(dialog.name).toBe('Weekdays at 08:00 UTC');

    const existingSchedule: Schedule = {
      scheduleId: 'sch-1',
      savedQueryId: 'sq-1',
      savedQueryName: 'Revenue by City Q4',
      name: 'Morning Executive Digest',
      format: 'xlsx',
      kind: 'RECURRING',
      cron: '0 8 * * MON-FRI',
      runAt: null,
      timezone: 'UTC',
      summary: 'Weekdays at 08:00 UTC',
      enabled: true,
      paused: false,
      pausedReason: null,
      nextFireAt: '2026-11-26T08:00:00Z',
      consecutiveFailures: 0,
      lastRunAt: null,
      lastReportId: null,
      lastOutcome: null,
      mine: true
    };

    dialogFixture.componentRef.setInput('visible', false);
    dialogFixture.detectChanges();
    dialogFixture.componentRef.setInput('schedule', existingSchedule);
    dialogFixture.componentRef.setInput('defaultName', 'Some Chat Title');
    dialogFixture.componentRef.setInput('visible', true);
    dialogFixture.detectChanges();

    expect(dialog.name).toBe('Morning Executive Digest');

    tick(350);
    const editPreviewReq = httpMock.expectOne(`${api.savedQueriesUrl}/schedule/preview`);
    editPreviewReq.flush({
      kind: 'RECURRING',
      cron: '0 8 * * MON-FRI',
      runAt: null,
      timezone: 'UTC',
      summary: 'Weekdays at 08:00 UTC',
      nextFireAt: '2026-11-26T08:00:00Z'
    });
    tick();

    expect(dialog.name).toBe('Morning Executive Digest');
  }));
});

describe('AssistantMessageComponent continuation and pagination behavior', () => {
  let fixture: ComponentFixture<AssistantMessageComponent>;
  let component: AssistantMessageComponent;
  let api: ApiService;
  let chatService: ChatService;
  let reportService: ReportService;
  let savedQueryService: SavedQueryService;
  let httpMock: HttpTestingController;

  const page1Message = (overrides?: Partial<ChatMessage>): ChatMessage => ({
    id: 'assist-page-1',
    role: 'assistant',
    questionForFeedback: 'Show paid orders',
    timestamp: new Date('2026-11-25T10:00:00Z'),
    result: {
      sql: 'SELECT order_id, total_amount FROM orders LIMIT 2',
      explanation: 'Lists paid orders.',
      answer: 'Showing rows 1–2 of 5.',
      language: 'en',
      columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
      rows: [{ order_id: 1, total_amount: 100 }, { order_id: 2, total_amount: 200 }],
      rowCount: 2,
      totalRowCount: 5,
      pagination: {
        offset: 0,
        limit: 2,
        page: 1,
        hasMore: true,
        nextCursor: 'v1.next-2',
        prevCursor: null,
        continuation: false,
        continuationAction: null,
        rootQuestion: 'Show paid orders',
        rootSql: 'SELECT order_id, total_amount FROM orders LIMIT 2',
        explicitRowLimit: false,
        reportCursor: 'v1.rep-1',
        capReached: false,
        reportRecommended: false,
        deterministicSummary: true,
        maxOffset: 10
      }
    },
    ...overrides
  });

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AssistantMessageComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideAnimationsAsync(),
        provideTransloco({ config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' } }),
        provideTranslocoMessageformat(),
        MessageService
      ]
    }).compileComponents();

    const transloco = TestBed.inject(TranslocoService);
    const enCatalog = await (await fetch('/i18n/en.json')).json();
    const arCatalog = await (await fetch('/i18n/ar.json')).json();
    transloco.setTranslation(enCatalog, 'en');
    transloco.setTranslation(arCatalog, 'ar');

    api = TestBed.inject(ApiService);
    chatService = TestBed.inject(ChatService);
    reportService = TestBed.inject(ReportService);
    savedQueryService = TestBed.inject(SavedQueryService);
    httpMock = TestBed.inject(HttpTestingController);

    reportService.capabilities.set({
      enabled: true,
      formats: ['csv', 'xlsx'],
      maxRows: 500_000,
      maxBytes: 134_217_728,
      anonymousAllowed: false,
      callerAllowed: true
    });
    savedQueryService.capabilities.set({
      enabled: true,
      canSave: true,
      canRun: true,
      anonymous: false,
      scope: 'deployment',
      formats: ['csv', 'xlsx'],
      scheduling: false,
      reportTtlDays: 7
    });

    fixture = TestBed.createComponent(AssistantMessageComponent);
    component = fixture.componentInstance;
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('appends rows on Load next while keeping rootSql and rootQuestion intact for Save', async () => {
    const msg = page1Message();
    chatService.messages.set([msg]);
    component.message = msg;
    component.isLatest = true;
    fixture.detectChanges();

    component.loadNextPage();
    const pagePromise = new Promise<void>(resolve => setTimeout(resolve, 0));

    const req = httpMock.expectOne(api.askPageUrl);
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ cursor: 'v1.next-2', synthesizeAnswer: false });
    req.flush({
      sql: 'SELECT order_id, total_amount FROM orders LIMIT 2 OFFSET 2',
      columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
      rows: [{ order_id: 3, total_amount: 300 }, { order_id: 4, total_amount: 400 }],
      rowCount: 2,
      totalRowCount: 5,
      pagination: {
        offset: 2,
        limit: 2,
        page: 2,
        hasMore: true,
        nextCursor: 'v1.next-4',
        prevCursor: 'v1.prev-0',
        continuation: true,
        continuationAction: 'CURSOR',
        rootQuestion: 'Show paid orders',
        rootSql: 'SELECT order_id, total_amount FROM orders LIMIT 2',
        explicitRowLimit: false,
        reportCursor: 'v1.rep-1',
        capReached: false,
        reportRecommended: false,
        deterministicSummary: true,
        maxOffset: 10
      }
    });

    await pagePromise;
    await fixture.whenStable();
    const updated = chatService.messages()[0];
    component.message = updated;
    fixture.detectChanges();

    expect(updated.result?.rows.length).toBe(4);
    expect(updated.result?.pagination?.nextCursor).toBe('v1.next-4');
    expect(component.effectiveSql).toBe('SELECT order_id, total_amount FROM orders LIMIT 2');
    expect(component.effectiveQuestion).toBe('Show paid orders');
  });

  it('marks message cursorExpired on 410 CURSOR_EXPIRED', async () => {
    const msg = page1Message();
    chatService.messages.set([msg]);
    component.message = msg;
    fixture.detectChanges();

    component.loadNextPage();
    const waitTick = new Promise<void>(resolve => setTimeout(resolve, 0));

    const req = httpMock.expectOne(api.askPageUrl);
    req.flush({ code: 'CURSOR_EXPIRED', message: 'Expired' }, { status: 410, statusText: 'Gone' });

    await waitTick;
    await fixture.whenStable();
    const updated = chatService.messages()[0];
    component.message = updated;
    fixture.detectChanges();

    expect(updated.cursorExpired).toBeTrue();
    expect(component.canPaginate).toBeFalse();
    expect(fixture.nativeElement.textContent).toContain('Results expired');
  });

  it('hides live pagination buttons on fromHistory messages, gates followUpChips on composerLocked, and routes unlocked chips via submitQuestion', () => {
    const historyMsg = page1Message({
      fromHistory: true,
      result: {
        ...page1Message().result!,
        pagination: {
          ...page1Message().result!.pagination!,
          nextCursor: null,
          prevCursor: null,
          reportCursor: null
        }
      }
    });
    chatService.composerLocked.set(true);
    component.message = historyMsg;
    component.isLatest = true;
    fixture.detectChanges();

    expect(component.canPaginate).toBeFalse();
    expect(component.followUpChips).toEqual([]);
    expect(fixture.nativeElement.textContent).not.toContain('Load next');

    // Unlocking composer (after /continue succeeds) enables reopened follow-up chips routed via submitQuestion
    chatService.composerLocked.set(false);
    fixture.detectChanges();
    expect(component.followUpChips).toEqual(['Next page']);

    const submitSpy = spyOn(chatService, 'submitQuestion');
    component.sendFollowUpChip('Next page');
    expect(submitSpy).toHaveBeenCalledWith('Next page');

    // Reopened Arabic transcript uses result.language === 'ar' even with English answer/fallback
    const arHistoryMsg = page1Message({
      fromHistory: true,
      questionForFeedback: 'more',
      result: {
        ...page1Message().result!,
        language: 'ar',
        answer: null,
        pagination: {
          ...page1Message().result!.pagination!,
          rootQuestion: 'Show orders',
          nextCursor: null,
          prevCursor: null,
          reportCursor: null
        }
      }
    });
    component.message = arHistoryMsg;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual(['الصفحة التالية']);
    component.sendFollowUpChip('الصفحة التالية');
    expect(submitSpy).toHaveBeenCalledWith('الصفحة التالية');

    const topMsg = page1Message({
      fromHistory: false,
      result: {
        ...page1Message().result!,
        pagination: {
          ...page1Message().result!.pagination!,
          explicitRowLimit: true
        }
      }
    });
    component.message = topMsg;
    fixture.detectChanges();

    component.save();
    expect(component.sqlCard?.includeLimit).toBeFalse();
  });

  it('exports reports using reportCursor without redirecting to Reports and renders bilingual follow-up chips', () => {
    const openDrawerSpy = spyOn(reportService, 'openDrawer');
    const enMsg = page1Message();
    component.message = enMsg;
    component.isLatest = true;
    fixture.detectChanges();

    expect(component.followUpChips).toEqual(['Next page']);
    expect(component.followUpChips).toBe(component.followUpChips);
    component.exportReport('csv');

    expect(openDrawerSpy).not.toHaveBeenCalled();
    expect(reportService.drawerOpen()).toBeFalse();

    const repReq = httpMock.expectOne(api.reportsUrl);
    expect(repReq.request.method).toBe('POST');
    expect(repReq.request.body.cursor).toBe('v1.rep-1');
    expect(repReq.request.body.question).toBeUndefined();
    repReq.flush({
      reportId: 'rep-99',
      status: 'READY',
      format: 'csv',
      progressStage: 'DONE'
    });
    expect(reportService.drawerOpen()).toBeFalse();
    expect(reportService.readyAttentionCount()).toBe(1);
    (reportService as unknown as { clearPoll: () => void }).clearPoll();

    const arMsg = page1Message({
      result: {
        ...page1Message().result!,
        language: 'ar',
        answer: 'عرض الصفوف 1–2 من أصل 5.'
      }
    });
    component.message = arMsg;
    fixture.detectChanges();
    expect(component.followUpArabic).toBeTrue();
    expect(component.followUpChips).toEqual(['الصفحة التالية']);
  });

  it('prepends non-overlapping rows on Previous while keeping nextCursor, renders offset range, and uses rootQuestion for regenerate', async () => {
    const midWindow = page1Message({
      questionForFeedback: 'more',
      result: {
        ...page1Message().result!,
        rows: [
          { order_id: 21, total_amount: 210 },
          { order_id: 22, total_amount: 220 }
        ],
        rowCount: 2,
        totalRowCount: 50,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 20,
          limit: 10,
          prevCursor: 'v1.prev-10',
          nextCursor: 'v1.next-22',
          hasMore: true,
          capReached: false,
          rootQuestion: 'Show paid orders'
        }
      }
    });
    chatService.messages.set([midWindow]);
    component.message = midWindow;
    component.isLatest = true;
    fixture.detectChanges();

    expect(component.rowRangeLabel).toBe('21–22 of 50 rows');
    expect(component.resultFootLeadCount).toBe('21–22');
    expect(component.resultFootRangeLabel).toBe('of 50 rows');

    const submitSpy = spyOn(chatService, 'submitQuestion');
    const regenSpy = spyOn(chatService, 'regenerateAnswer');
    component.regenerate();
    component.generateExplanation();
    expect(submitSpy).toHaveBeenCalledWith('Show paid orders');
    expect(regenSpy).toHaveBeenCalledWith('Show paid orders', midWindow.id);

    component.loadPreviousPage();
    const waitTick = new Promise<void>(resolve => setTimeout(resolve, 0));
    const req = httpMock.expectOne(api.askPageUrl);
    req.flush({
      sql: 'SELECT order_id, total_amount FROM orders LIMIT 10 OFFSET 10',
      columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
      rows: [
        { order_id: 19, total_amount: 190 },
        { order_id: 20, total_amount: 200 },
        { order_id: 21, total_amount: 210 } // overlapping edge row must not duplicate
      ],
      rowCount: 3,
      totalRowCount: 50,
      pagination: {
        ...midWindow.result!.pagination!,
        offset: 18,
        limit: 10,
        prevCursor: 'v1.prev-8',
        nextCursor: 'v1.next-21',
        hasMore: true
      }
    });

    await waitTick;
    await fixture.whenStable();
    const updated = chatService.messages()[0];
    expect(updated.result?.rows.map(r => r['order_id'])).toEqual([19, 20, 21, 22]);
    expect(updated.result?.pagination?.offset).toBe(18);
    expect(updated.result?.pagination?.prevCursor).toBe('v1.prev-8');
    expect(updated.result?.pagination?.nextCursor).toBe('v1.next-22');
    expect(updated.result?.pagination?.hasMore).toBeTrue();
  });

  it('triggers inline next-page fetch and Export full report chips', async () => {
    const msg = page1Message();
    chatService.messages.set([msg]);
    component.message = msg;
    component.isLatest = true;
    fixture.detectChanges();

    const loadNextSpy = spyOn(component, 'loadNextPage');
    component.sendFollowUpChip('Next page');
    expect(loadNextSpy).toHaveBeenCalled();

    const capped = page1Message({
      result: {
        ...page1Message().result!,
        pagination: {
          ...page1Message().result!.pagination!,
          hasMore: true,
          capReached: true,
          nextCursor: null,
          reportRecommended: true
        }
      }
    });
    component.message = capped;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual(['Export full report']);

    const exportSpy = spyOn(component, 'exportReport');
    component.sendFollowUpChip('Export full report');
    expect(exportSpy).toHaveBeenCalledWith('xlsx');
  });

  it('suppresses empty table/sql/actions chrome on zero-row BoundaryNotice and wires expand scrollHeight', () => {
    const noticeMsg = page1Message({
      result: {
        sql: '',
        answer: 'All 5 matching rows have already been displayed.',
        language: 'en',
        columns: [],
        rows: [],
        rowCount: 0,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 5,
          hasMore: false,
          nextCursor: null,
          continuation: true,
          continuationAction: 'NEXT_PAGE',
          capReached: true,
          reportRecommended: true
        }
      }
    });
    component.message = noticeMsg;
    component.isLatest = true;
    fixture.detectChanges();

    expect(component.isBoundaryNotice).toBeTrue();
    expect(fixture.nativeElement.querySelector('.query-meta')).toBeNull();
    expect(fixture.nativeElement.querySelector('section.result')).toBeNull();
    expect(fixture.nativeElement.querySelector('.actions')).toBeNull();
    expect(fixture.nativeElement.querySelector('.answer')?.textContent).toContain('already been displayed');
    expect(component.followUpChips).toEqual(['Export full report']);

    // Expand toggle forwards 70vh scrollHeight to DataTableComponent
    const dataMsg = page1Message();
    component.message = dataMsg;
    fixture.detectChanges();
    expect(component.dataTable?.scrollHeight).toBe('480px');
    component.expanded.set(true);
    fixture.detectChanges();
    expect(component.dataTable?.scrollHeight).toBe('70vh');
  });

  it('surfaces non-410/400 pagination errors on the message card without marking cursorExpired', async () => {
    const msg = page1Message();
    chatService.messages.set([msg]);
    component.message = msg;
    component.isLatest = true;
    fixture.detectChanges();

    component.loadNextPage();
    const waitTick = new Promise<void>(resolve => setTimeout(resolve, 0));
    const req = httpMock.expectOne(api.askPageUrl);
    req.flush(
      { code: 'TOO_MANY_CONCURRENT_QUERIES', message: 'Too many concurrent queries' },
      { status: 429, statusText: 'Too Many Requests' }
    );

    await waitTick;
    await fixture.whenStable();
    const updated = chatService.messages()[0];
    component.message = updated;
    fixture.detectChanges();

    expect(updated.cursorExpired).toBeFalse();
    expect(updated.pageError).toBe('Too many concurrent queries');
    expect(fixture.nativeElement.querySelector('.pagination-error')?.textContent).toContain(
      'Too many concurrent queries'
    );
  });

  it('handles reopened BoundaryNotice chrome suppression, terminal vs cap-reached vs recoverable chips, and context-cleared boundary', () => {
    const priorDataTurn = page1Message({
      id: 'assist-data-1',
      fromHistory: true,
      result: {
        ...page1Message().result!,
        pagination: {
          ...page1Message().result!.pagination!,
          hasMore: true,
          capReached: false,
          nextCursor: null
        }
      }
    });

    const mkNotice = (
      id: string,
      action: string,
      answer: string,
      overrides?: Partial<NonNullable<NonNullable<ChatMessage['result']>['pagination']>>,
      lang = 'en'
    ): ChatMessage => ({
      id,
      role: 'assistant',
      fromHistory: true,
      questionForFeedback: 'more',
      timestamp: new Date('2026-11-25T10:01:00Z'),
      result: {
        sql: '',
        answer,
        language: lang,
        columns: [],
        rows: [],
        rowCount: 0,
        pagination: {
          offset: 0,
          limit: 2,
          page: 1,
          hasMore: false,
          nextCursor: null,
          prevCursor: null,
          continuation: true,
          continuationAction: action,
          rootQuestion: 'Show paid orders',
          rootSql: 'SELECT order_id, total_amount FROM orders LIMIT 2',
          explicitRowLimit: false,
          reportCursor: null,
          capReached: false,
          reportRecommended: false,
          ...overrides
        }
      }
    });

    // Terminal exhausted notice -> []
    const exhausted = mkNotice('assist-exh', 'NEXT_PAGE', 'All 5 matching rows have already been displayed.');
    chatService.messages.set([priorDataTurn, exhausted]);
    chatService.composerLocked.set(false);
    component.message = exhausted;
    component.isLatest = true;
    fixture.detectChanges();
    expect(component.isBoundaryNotice).toBeTrue();
    expect(fixture.nativeElement.querySelector('.query-meta')).toBeNull();
    expect(fixture.nativeElement.querySelector('section.result')).toBeNull();
    expect(fixture.nativeElement.querySelector('.actions')).toBeNull();
    expect(component.followUpChips).toEqual([]);

    // Terminal invalid notice -> []
    const invalidNextN = mkNotice('assist-inv-n', 'NEXT_N', 'Please specify a valid page number or row count greater than zero.');
    chatService.messages.set([priorDataTurn, invalidNextN]);
    component.message = invalidNextN;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual([]);

    const invalidGoto = mkNotice('assist-inv-g', 'GOTO_PAGE', 'Please specify a valid page number or row count greater than zero.', {
      boundaryCode: 'INVALID_NUMBER'
    });
    chatService.messages.set([priorDataTurn, invalidGoto]);
    component.message = invalidGoto;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual([]);

    // Cap-reached notice -> ['Export full report']
    const capNotice = mkNotice('assist-cap', 'NEXT_PAGE', 'Interactive chat is capped.', {
      capReached: true,
      reportRecommended: true
    });
    chatService.messages.set([priorDataTurn, capNotice]);
    component.message = capNotice;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual(['Export full report']);

    // Recoverable PREV_PAGE / GOTO_PAGE notice emits Next page / التالي when prior in-context turn has hasMore && !capReached
    const prevNotice = mkNotice('assist-prev', 'PREV_PAGE', 'You are already on the first page (rows 1–2).');
    chatService.messages.set([priorDataTurn, prevNotice]);
    component.message = prevNotice;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual(['Next page']);

    const gotoNoticeAr = mkNotice('assist-goto-ar', 'GOTO_PAGE', 'لا توجد نتائج في الصفحة رقم 9.', {}, 'ar');
    chatService.messages.set([priorDataTurn, gotoNoticeAr]);
    component.message = gotoNoticeAr;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual(['الصفحة التالية']);

    // Context-cleared note divider stops backward scan -> []
    const clearedNote: ChatMessage = {
      id: 'note-1',
      role: 'note',
      text: 'Context cleared.',
      timestamp: new Date('2026-11-25T10:02:00Z')
    };
    const afterClearNotice = mkNotice('assist-after-clear', 'PREV_PAGE', 'You are already on the first page.');
    chatService.messages.set([priorDataTurn, clearedNote, afterClearNotice]);
    component.message = afterClearNotice;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual([]);
  });

  it('displays accurate truncated preview counts, Stored preview badge, and filter footer for reopened heavy previews', () => {
    const previewRows = Array.from({ length: 100 }, (_, i) => ({
      order_id: i + 1,
      total_amount: i < 5 ? 999 : 100
    }));
    const heavyHistoryMsg: ChatMessage = {
      id: 'assist-heavy',
      role: 'assistant',
      fromHistory: true,
      previewTruncated: true,
      questionForFeedback: 'Show paid orders',
      timestamp: new Date('2026-11-25T10:00:00Z'),
      result: {
        sql: 'SELECT order_id, total_amount FROM orders',
        answer: 'Showing rows 1–1000.',
        language: 'en',
        columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
        rows: previewRows,
        rowCount: 1000,
        totalRowCount: 1000,
        pagination: {
          offset: 0,
          limit: 100,
          page: 1,
          hasMore: false,
          nextCursor: null,
          prevCursor: null,
          continuation: false,
          continuationAction: null,
          rootQuestion: 'Show paid orders',
          rootSql: 'SELECT order_id, total_amount FROM orders',
          explicitRowLimit: false,
          reportCursor: null,
          capReached: false,
          reportRecommended: false
        }
      }
    };

    component.message = heavyHistoryMsg;
    fixture.detectChanges();

    expect(component.isStoredPreviewTruncated).toBeTrue();
    expect(fixture.nativeElement.querySelector('.query-meta')?.textContent).toContain('100 of 1000 rows');
    expect(fixture.nativeElement.querySelector('.seg-tab.active .seg-badge')?.textContent?.trim()).toBe('100');
    const footEl = fixture.nativeElement.querySelector('.result-foot:not(.sql-foot)') as HTMLElement;
    expect(footEl?.textContent).toContain('Stored preview');

    // Filter down to 5 rows (total_amount === 999)
    component.tableFilter.set('999');
    fixture.detectChanges();
    const filteredFootText = fixture.nativeElement.querySelector('.result-foot:not(.sql-foot)')?.textContent ?? '';
    expect(filteredFootText).toContain('5 of 100 preview rows');
    expect(filteredFootText).toContain('filtered');
    expect(filteredFootText).toContain('Stored preview');
  });

  it('shows Load next, omits Interactive view capped, and highlights Run full report with btn primary on SHOW_ALL with reportRecommended', () => {
    const showAllMsg = page1Message({
      result: {
        ...page1Message().result!,
        pagination: {
          ...page1Message().result!.pagination!,
          continuation: true,
          continuationAction: 'SHOW_ALL',
          hasMore: true,
          capReached: false,
          reportRecommended: true,
          nextCursor: 'v1.next-all'
        }
      }
    });
    chatService.messages.set([showAllMsg]);
    component.message = showAllMsg;
    component.isLatest = true;
    fixture.detectChanges();

    const footEl = fixture.nativeElement.querySelector('.result-foot:not(.sql-foot)') as HTMLElement;
    expect(footEl.textContent).toContain('Load next');
    expect(footEl.textContent).not.toContain('Interactive view capped');
    const runReportBtn = Array.from(footEl.querySelectorAll('p-button')).find(el =>
      el.textContent?.includes('Run full report')
    );
    expect(runReportBtn).toBeTruthy();
    expect(runReportBtn?.querySelector('.btn.primary')).toBeTruthy();

    // Reopened capped history card still shows Interactive view capped alongside Stored preview
    const reopenedCapped = page1Message({
      fromHistory: true,
      previewTruncated: true,
      result: {
        ...page1Message().result!,
        rowCount: 200,
        totalRowCount: 20000,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 9800,
          hasMore: true,
          nextCursor: null,
          prevCursor: null,
          reportCursor: null,
          capReached: true,
          reportRecommended: true
        }
      }
    });
    component.message = reopenedCapped;
    fixture.detectChanges();
    const reopenedFoot = fixture.nativeElement.querySelector('.result-foot:not(.sql-foot)') as HTMLElement;
    expect(reopenedFoot.textContent).toContain('Stored preview');
    expect(reopenedFoot.textContent).toContain('Interactive view capped');
  });

  it('maps totalRowCount, language, and previewTruncated in ChatService.openChat transcript hydration', async () => {
    const fetchSpy = spyOn(window, 'fetch').and.callFake((input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.endsWith('/chats/conv-reopen')) {
        return Promise.resolve(
          new Response(
            JSON.stringify({
              chat: {
                conversationId: 'conv-reopen',
                title: 'Reopened',
                pinned: false,
                contextClearedAt: null,
                createdAt: '2026-11-25T10:00:00Z',
                updatedAt: '2026-11-25T10:01:00Z'
              },
              messages: [
                {
                  messageId: 'm1',
                  question: 'Show orders',
                  outcome: 'SUCCESS',
                  sql: 'SELECT id FROM orders LIMIT 5',
                  explanation: 'Orders',
                  answer: 'Showing rows 1–5.',
                  language: 'ar',
                  rowCount: 12,
                  totalRowCount: 25,
                  previewTruncated: true,
                  columns: [{ name: 'id', typeName: 'INT' }],
                  rows: [{ id: 1 }, { id: 2 }],
                  createdAt: '2026-11-25T10:00:00Z',
                  continuation: false,
                  pagination: {
                    offset: 0,
                    limit: 5,
                    page: 1,
                    hasMore: true,
                    nextCursor: null,
                    prevCursor: null,
                    continuation: false,
                    continuationAction: null,
                    rootQuestion: 'Show orders',
                    rootSql: 'SELECT id FROM orders LIMIT 5',
                    explicitRowLimit: false,
                    reportCursor: null,
                    capReached: false,
                    reportRecommended: false
                  }
                }
              ],
              olderMessageId: null
            }),
            { status: 200, headers: { 'Content-Type': 'application/json' } }
          )
        );
      }
      if (url.endsWith('/chats/conv-reopen/continue')) {
        return Promise.resolve(new Response('{}', { status: 200 }));
      }
      return Promise.resolve(new Response('{}', { status: 404 }));
    });

    await chatService.openChat('conv-reopen');

    expect(fetchSpy).toHaveBeenCalled();
    const assistant = chatService.messages()[1];
    expect(assistant.fromHistory).toBeTrue();
    expect(assistant.previewTruncated).toBeTrue();
    expect(assistant.result?.language).toBe('ar');
    expect(assistant.result?.totalRowCount).toBe(25);
    expect(chatService.composerLocked()).toBeFalse();
  });

  it('uses loaded-rows denominator when filtering non-truncated offset slices and singularizes 1 row', () => {
    const offsetSlice: ChatMessage = page1Message({
      id: 'assist-offset-slice',
      fromHistory: true,
      previewTruncated: false,
      result: {
        ...page1Message().result!,
        rows: [
          { order_id: 1001, total_amount: 100 },
          { order_id: 1002, total_amount: 999 }
        ],
        rowCount: 2,
        totalRowCount: 1653,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 1000,
          limit: 100,
          page: 11,
          hasMore: true,
          nextCursor: null,
          prevCursor: null,
          reportCursor: null
        }
      }
    });
    component.message = offsetSlice;
    fixture.detectChanges();
    component.tableFilter.set('999');
    fixture.detectChanges();

    const footText = fixture.nativeElement.querySelector('.result-foot:not(.sql-foot)')?.textContent ?? '';
    expect(footText).toContain('1 of 2 loaded rows');
    expect(footText).not.toContain('1653');

    const singleRow: ChatMessage = page1Message({
      id: 'assist-single',
      result: {
        ...page1Message().result!,
        rows: [{ order_id: 1, total_amount: 100 }],
        rowCount: 1,
        totalRowCount: 1,
        pagination: {
          ...page1Message().result!.pagination!,
          hasMore: false,
          nextCursor: null
        }
      }
    });
    component.tableFilter.set('');
    component.message = singleRow;
    fixture.detectChanges();
    expect(component.rowRangeLabel).toBe('1 row');
    expect(component.resultFootRangeLabel).toBe('of 1 row');
  });

  it('emits Next page alongside Export full report on SHOW_ALL ceiling notice and uses English chips on English answers under Arabic rootQuestion', () => {
    const showAllTurn = page1Message({
      id: 'assist-showall-1',
      result: {
        ...page1Message().result!,
        answer: 'Showing rows 1–1000 of 1653. Interactive chat is limited to 1000 rows at once.',
        language: 'en',
        pagination: {
          ...page1Message().result!.pagination!,
          rootQuestion: 'من هم العملاء النشطون؟',
          continuation: true,
          continuationAction: 'SHOW_ALL',
          hasMore: true,
          capReached: false,
          reportRecommended: true
        }
      }
    });
    chatService.messages.set([showAllTurn]);
    component.message = showAllTurn;
    component.isLatest = true;
    fixture.detectChanges();
    expect(component.followUpArabic).toBeFalse();
    expect(component.followUpChips).toEqual(['Next page', 'Export full report']);

    const ceilingNotice: ChatMessage = {
      id: 'assist-showall-ceiling',
      role: 'assistant',
      questionForFeedback: 'show all',
      timestamp: new Date('2026-11-25T10:02:00Z'),
      result: {
        sql: '',
        answer: 'Rows 1–1000 are already shown (the single-view interactive ceiling). Say "more" to keep browsing.',
        language: 'en',
        columns: [],
        rows: [],
        rowCount: 0,
        pagination: {
          ...showAllTurn.result!.pagination!,
          hasMore: false,
          nextCursor: null,
          capReached: false,
          reportRecommended: true
        }
      }
    };
    chatService.messages.set([showAllTurn, ceilingNotice]);
    component.message = ceilingNotice;
    component.isLatest = true;
    fixture.detectChanges();
    expect(component.followUpChips).toEqual(['Next page', 'Export full report']);
  });

  it('preserves reportRecommended and syncs deterministic continuation prose across live loadPage fetches, and removes welcome hero on submit', async () => {
    const showAllMsg = page1Message({
      id: 'assist-live-showall',
      result: {
        ...page1Message().result!,
        answer: 'Showing rows 1–2 of 5. Interactive chat is limited to 2 rows at once — run a full report (CSV/XLSX) to export all rows.',
        pagination: {
          ...page1Message().result!.pagination!,
          continuation: true,
          continuationAction: 'SHOW_ALL',
          hasMore: true,
          capReached: false,
          reportRecommended: true,
          deterministicSummary: true,
          maxOffset: 10,
          nextCursor: 'v1.next-2'
        }
      }
    });
    chatService.messages.set([showAllMsg]);
    component.message = showAllMsg;
    component.isLatest = true;
    fixture.detectChanges();

    component.loadNextPage();
    const wait1 = new Promise<void>(resolve => setTimeout(resolve, 0));
    const req1 = httpMock.expectOne(api.askPageUrl);
    req1.flush({
      sql: 'SELECT order_id, total_amount FROM orders LIMIT 2 OFFSET 2',
      columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
      rows: [{ order_id: 3, total_amount: 300 }, { order_id: 4, total_amount: 400 }],
      rowCount: 2,
      totalRowCount: 5,
      pagination: {
        offset: 2,
        limit: 2,
        page: 2,
        hasMore: true,
        nextCursor: 'v1.next-4',
        prevCursor: 'v1.prev-0',
        continuation: true,
        continuationAction: 'CURSOR',
        rootQuestion: 'Show paid orders',
        rootSql: 'SELECT order_id, total_amount FROM orders LIMIT 2',
        explicitRowLimit: false,
        reportCursor: 'v1.rep-1',
        capReached: false,
        reportRecommended: false,
        deterministicSummary: true,
        maxOffset: 10
      }
    });
    await wait1;
    await fixture.whenStable();

    const afterNext1 = chatService.messages()[0];
    expect(afterNext1.result?.pagination?.reportRecommended).toBeTrue();
    expect(afterNext1.result?.answer).toContain('Showing rows 1–4 of 5.');

    component.message = afterNext1;
    fixture.detectChanges();
    component.loadNextPage();
    const wait2 = new Promise<void>(resolve => setTimeout(resolve, 0));
    const req2 = httpMock.expectOne(api.askPageUrl);
    req2.flush({
      sql: 'SELECT order_id, total_amount FROM orders LIMIT 2 OFFSET 4',
      columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
      rows: [{ order_id: 5, total_amount: 500 }],
      rowCount: 1,
      totalRowCount: 5,
      pagination: {
        offset: 4,
        limit: 2,
        page: 3,
        hasMore: false,
        nextCursor: null,
        prevCursor: 'v1.prev-2',
        continuation: true,
        continuationAction: 'CURSOR',
        rootQuestion: 'Show paid orders',
        rootSql: 'SELECT order_id, total_amount FROM orders LIMIT 2',
        explicitRowLimit: false,
        reportCursor: 'v1.rep-1',
        capReached: false,
        reportRecommended: false,
        deterministicSummary: true,
        maxOffset: 10
      }
    });
    await wait2;
    await fixture.whenStable();

    const afterExhaust = chatService.messages()[0];
    expect(afterExhaust.result?.pagination?.hasMore).toBeFalse();
    expect(afterExhaust.result?.pagination?.reportRecommended).toBeFalse();
    expect(afterExhaust.result?.answer).toBe('Showing all 5 matching rows.');

    // Submitting a question in a fresh chat removes the welcome hero message
    chatService.messages.set([chatService.createWelcomeMessage()]);
    spyOn(window, 'fetch').and.resolveTo(new Response('', { status: 200 }));
    await chatService.submitQuestion('Hello');
    expect(chatService.messages().some(m => m.role === 'welcome')).toBeFalse();
    expect(chatService.messages()[0].role).toBe('user');
  });

  it('does not treat turn-local rowCount as global total when totalRowCount is null and preserves LLM continuation prose on loadPage', async () => {
    // 1. Offset > 0 with totalRowCount === null and rowCount > offset + shownRows must NOT render "6–7 of 12 rows"
    const offsetUnknownTotal = page1Message({
      id: 'assist-offset-null-total',
      fromHistory: true,
      previewTruncated: true,
      result: {
        ...page1Message().result!,
        rowCount: 12,
        totalRowCount: null,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 5,
          hasMore: true,
          nextCursor: null,
          prevCursor: null,
          reportCursor: null
        }
      }
    });
    component.message = offsetUnknownTotal;
    fixture.detectChanges();
    expect(component.rowRangeLabel).toBe('6–7 rows');
    expect(component.resultFootLeadCount).toBe('6–7');
    expect(component.resultFootRangeLabel).toBe('rows');

    // 2. Offset === 0 with totalRowCount === null and hasMore === true distinguishes loaded rows from total rows
    const page1TruncatedUnknownTotal = page1Message({
      id: 'assist-p1-null-total',
      fromHistory: true,
      previewTruncated: true,
      result: {
        ...page1Message().result!,
        rowCount: 10,
        totalRowCount: null,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 0,
          hasMore: true,
          nextCursor: null
        }
      }
    });
    component.message = page1TruncatedUnknownTotal;
    fixture.detectChanges();
    expect(component.rowRangeLabel).toBe('2 of 10 loaded rows');
    expect(component.resultFootRangeLabel).toBe('of 10 loaded rows');

    const livePage1UnknownTotal = page1Message({
      id: 'assist-live-p1-null-total',
      result: {
        ...page1Message().result!,
        rowCount: 2,
        totalRowCount: null,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 0,
          hasMore: true
        }
      }
    });
    component.message = livePage1UnknownTotal;
    fixture.detectChanges();
    expect(component.rowRangeLabel).toBe('2 rows');
    expect(component.resultFootRangeLabel).toBe('rows');

    // 3. Continuation turn with an LLM-synthesized answer preserves that answer across inline loadPage
    const llmAnswer = 'Enterprise renewals accounted for $14,200 across this batch.';
    const llmContMsg = page1Message({
      id: 'assist-llm-cont',
      result: {
        ...page1Message().result!,
        answer: llmAnswer,
        pagination: {
          ...page1Message().result!.pagination!,
          offset: 2,
          page: 2,
          continuation: true,
          continuationAction: 'NEXT_PAGE',
          deterministicSummary: false,
          nextCursor: 'v1.next-4',
          prevCursor: 'v1.prev-0'
        }
      }
    });
    chatService.messages.set([llmContMsg]);
    component.message = llmContMsg;
    fixture.detectChanges();

    component.loadNextPage();
    const waitLlm = new Promise<void>(resolve => setTimeout(resolve, 0));
    const llmReq = httpMock.expectOne(api.askPageUrl);
    llmReq.flush({
      sql: 'SELECT order_id, total_amount FROM orders LIMIT 2 OFFSET 4',
      columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
      rows: [{ order_id: 5, total_amount: 500 }],
      rowCount: 1,
      totalRowCount: 5,
      pagination: {
        ...llmContMsg.result!.pagination!,
        offset: 4,
        page: 3,
        hasMore: false,
        nextCursor: null
      }
    });
    await waitLlm;
    await fixture.whenStable();
    expect(chatService.messages()[0].result?.answer).toBe(llmAnswer);
  });
});

describe('AssistantMessageComponent deterministic result charts (@defer integration)', () => {
  let fixture: ComponentFixture<AssistantMessageComponent>;
  let component: AssistantMessageComponent;
  let schemaService: SchemaService;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      deferBlockBehavior: DeferBlockBehavior.Playthrough,
      imports: [AssistantMessageComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideAnimationsAsync(),
        provideTransloco({ config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' } }),
        provideTranslocoMessageformat(),
        MessageService
      ]
    }).compileComponents();

    const transloco = TestBed.inject(TranslocoService);
    const enCatalog = await (await fetch('/i18n/en.json')).json();
    const arCatalog = await (await fetch('/i18n/ar.json')).json();
    transloco.setTranslation(enCatalog, 'en');
    transloco.setTranslation(arCatalog, 'ar');

    schemaService = TestBed.inject(SchemaService);
    schemaService.schema.set(null);

    fixture = TestBed.createComponent(AssistantMessageComponent);
    component = fixture.componentInstance;
  });

  it('auto-opens Chart tab on high-confidence aggregate even when schema() is null and renders p-chart', async () => {
    const msg: ChatMessage = {
      id: 'chart-high-1',
      role: 'assistant',
      timestamp: new Date('2026-12-25T10:00:00Z'),
      result: {
        sql: 'SELECT h.hub_code, COUNT(*) AS shipments FROM hubs h GROUP BY h.hub_code',
        columns: [{ name: 'hub_code', typeName: 'VARCHAR' }, { name: 'shipments', typeName: 'BIGINT' }],
        rows: [
          { hub_code: 'CAI', shipments: 45 },
          { hub_code: 'DXB', shipments: 30 },
          { hub_code: 'JED', shipments: 20 }
        ],
        rowCount: 3
      }
    };
    component.message = msg;
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(component.chartSpec()?.autoActivate).toBeTrue();
    expect(component.tab()).toBe('chart');
    expect(fixture.nativeElement.querySelector('nabeh-result-chart')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('canvas')).toBeTruthy();
    // Header Export button renders even when server reports are disabled, with client-side PNG/CSV only
    expect(component.canExport).toBeFalse();
    expect(component.canShowExportMenu).toBeTrue();
    expect(fixture.nativeElement.querySelector('.export-btn')).toBeTruthy();
    expect(component.exportItems().some(item => item.label === 'Chart image (PNG)')).toBeTrue();
    expect(component.exportItems().some(item => item.label === 'Visible rows (CSV)')).toBeTrue();
    expect(component.exportItems().some(item => item.label?.includes('Full report'))).toBeFalse();

    // Switching to Table hides Chart image (PNG) from Export menu
    component.selectTab('table');
    fixture.detectChanges();
    expect(component.exportItems().some(item => item.label === 'Chart image (PNG)')).toBeFalse();
  });

  it('defaults to Table on paginated results while keeping Chart tab available and preserves userPickedTab on updates', async () => {
    const baseMsg: ChatMessage = {
      id: 'chart-paged-1',
      role: 'assistant',
      timestamp: new Date('2026-12-25T10:00:00Z'),
      result: {
        sql: 'SELECT hub_code, COUNT(*) AS shipments FROM hubs GROUP BY hub_code',
        columns: [{ name: 'hub_code', typeName: 'VARCHAR' }, { name: 'shipments', typeName: 'BIGINT' }],
        rows: [
          { hub_code: 'H1', shipments: 10 },
          { hub_code: 'H2', shipments: 20 }
        ],
        rowCount: 2,
        totalRowCount: 30,
        pagination: {
          offset: 0, limit: 2, page: 1, hasMore: true, continuation: false,
          explicitRowLimit: false, capReached: false, reportRecommended: false
        }
      }
    };
    component.message = baseMsg;
    fixture.detectChanges();
    expect(component.chartSpec()).not.toBeNull();
    expect(component.chartSpec()?.autoActivate).toBeFalse();
    expect(component.tab()).toBe('table');

    // User switches to Chart and more rows arrive (>25 categories): tab stays 'chart', caps instead of dropping
    component.selectTab('chart');
    fixture.detectChanges();
    const expandedRows = Array.from({ length: 30 }, (_, i) => ({ hub_code: `H${i + 1}`, shipments: 50 - i }));
    component.message = {
      ...baseMsg,
      result: {
        ...baseMsg.result!,
        rows: expandedRows,
        rowCount: 30,
        pagination: { ...baseMsg.result!.pagination!, hasMore: false }
      }
    };
    fixture.detectChanges();
    await fixture.whenStable();
    expect(component.tab()).toBe('chart');
    expect(component.chartSpec()?.notices).toContain(jasmine.objectContaining({
      code: 'CATEGORY_CAPPED',
      params: { shown: 25, total: 30 }
    }));
  });

  it('omits Chart tab on 1x1 scalar, duplicate categories, and 3-column raw entity listings', () => {
    const cases: ChatMessage[] = [
      {
        id: 'scalar', role: 'assistant', timestamp: new Date(),
        result: {
          sql: 'SELECT COUNT(*) AS cnt FROM orders',
          columns: [{ name: 'cnt', typeName: 'BIGINT' }],
          rows: [{ cnt: 42 }],
          rowCount: 1
        }
      },
      {
        id: 'dup', role: 'assistant', timestamp: new Date(),
        result: {
          sql: 'SELECT city, amount FROM t',
          columns: [{ name: 'city', typeName: 'VARCHAR' }, { name: 'amount', typeName: 'DECIMAL' }],
          rows: [{ city: 'Cairo', amount: 10 }, { city: 'Cairo', amount: 20 }],
          rowCount: 2
        }
      },
      {
        id: 'raw-3col', role: 'assistant', timestamp: new Date(),
        result: {
          sql: 'SELECT order_id, total_amount, ordered_at FROM orders ORDER BY ordered_at DESC LIMIT 50',
          columns: [
            { name: 'order_id', typeName: 'INT' },
            { name: 'total_amount', typeName: 'DECIMAL' },
            { name: 'ordered_at', typeName: 'DATETIME' }
          ],
          rows: [
            { order_id: 1, total_amount: 100, ordered_at: '2026-01-01T10:00:00' },
            { order_id: 2, total_amount: 200, ordered_at: '2026-01-02T10:00:00' }
          ],
          rowCount: 2
        }
      }
    ];

    for (const c of cases) {
      component.message = c;
      fixture.detectChanges();
      expect(component.chartSpec()).withContext(c.id).toBeNull();
      expect(component.tab()).withContext(c.id).toBe('table');
      expect(fixture.nativeElement.querySelector('.seg-tab .pi-chart-bar')).withContext(c.id).toBeNull();
    }
  });
});
