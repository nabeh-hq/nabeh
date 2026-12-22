import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { provideTransloco, TranslocoService } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { ConfirmationService, MessageService } from 'primeng/api';
import { SavedQueriesPageComponent } from './saved-queries-page.component';
import { LayoutService } from '../../core/services/layout.service';
import { ReportService } from '../../core/services/report.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { SavedQuery } from '../../core/models/saved-query.models';

describe('SavedQueriesPageComponent', () => {
  let fixture: ComponentFixture<SavedQueriesPageComponent>;
  let component: SavedQueriesPageComponent;
  let service: SavedQueryService;
  let httpMock: HttpTestingController;

  const sample: SavedQuery = {
    savedQueryId: 'sq-1',
    name: 'Cairo delivered shipments',
    sql: "SELECT COUNT(*) FROM shipments WHERE status = 'DELIVERED'",
    format: 'xlsx',
    createdAt: '2026-11-22T08:00:00Z',
    updatedAt: '2026-11-22T09:00:00Z',
    lastUsedAt: '2026-11-22T09:00:00Z',
    lastRunAt: '2026-11-22T09:00:00Z',
    lastReportId: null,
    lastRunBy: 'admin',
    lastRunStatus: 'READY',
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
      imports: [SavedQueriesPageComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideAnimationsAsync(),
        provideTransloco({ config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' } }),
        provideTranslocoMessageformat(),
        MessageService,
        ConfirmationService
      ]
    }).compileComponents();

    const transloco = TestBed.inject(TranslocoService);
    transloco.setTranslation(await (await fetch('/i18n/en.json')).json(), 'en');
    transloco.setTranslation(await (await fetch('/i18n/ar.json')).json(), 'ar');

    service = TestBed.inject(SavedQueryService);
    httpMock = TestBed.inject(HttpTestingController);
    service.capabilities.set({
      enabled: true,
      canSave: true,
      canRun: true,
      anonymous: false,
      scope: 'deployment',
      formats: ['csv', 'xlsx'],
      scheduling: false,
      reportTtlDays: 7
    });
    service.items.set([sample]);
    service.total.set(1);

    fixture = TestBed.createComponent(SavedQueriesPageComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('renders SQL workbench inspector without duplicate Edit SQL button and toggles to subgrid gallery', () => {
    const el: HTMLElement = fixture.nativeElement;
    expect(el.textContent).toContain('Cairo delivered shipments');
    expect(el.querySelector('.sq-sql-code')).not.toBeNull();
    expect(el.querySelector('.nb-status-dot.ok')).not.toBeNull();

    const sqlBarText = el.querySelector('.sq-sql-bar')?.textContent ?? '';
    expect(sqlBarText).toContain('Copy SQL');
    expect(sqlBarText).not.toContain('Edit SQL');

    component.layoutMode.set('gallery');
    fixture.detectChanges();
    expect(el.querySelector('.sq-gallery-grid')).not.toBeNull();
    expect(el.querySelector('.sq-gal-card > header.sq-gal-head')).not.toBeNull();
    expect(el.querySelector('.sq-gal-card > .sq-gal-sql-box')).not.toBeNull();
    expect(el.querySelector('.sq-gal-card > footer.sq-gal-foot')).not.toBeNull();
    expect(el.querySelector('.nb-paginator-card.standalone')).not.toBeNull();
    expect(el.querySelector('.sq-workbench')).toBeNull();
  });

  it('composes quick scope pills with drawer filters and shows clickable removable filter chips', () => {
    component.toggleQuickScope('mine');
    const req1 = httpMock.expectOne(r => r.method === 'GET' && r.url.includes('/api/saved-queries'));
    expect(req1.request.params.get('mine')).toBe('true');
    req1.flush({ items: [sample], total: 1 });

    component.toggleQuickScope('attention');
    const req2 = httpMock.expectOne(r => r.method === 'GET' && r.url.includes('/api/saved-queries'));
    expect(req2.request.params.get('mine')).toBe('true');
    expect(req2.request.params.get('needsAttention')).toBe('true');
    req2.flush({ items: [sample], total: 1 });
    fixture.detectChanges();

    expect(service.activeFilterCount()).toBe(2);
    expect(component.activeChips().map(c => c.key)).toEqual(['ownership', 'runStatus']);
    const el: HTMLElement = fixture.nativeElement;
    const chipsText = el.querySelector('.nb-fd-chips-row')?.textContent ?? '';
    expect(chipsText).toContain('Owner:');
    expect(chipsText).toContain('Created by me');
    expect(chipsText).toContain('Needs attention');
  });

  it('validates inverted created date ranges and recovers via one-click swap', () => {
    component.onDateFieldChange('created', 'from', '2026-11-22T12:00');
    httpMock
      .expectOne(r => r.method === 'GET' && r.url.includes('/api/saved-queries'))
      .flush({ items: [sample], total: 1 });

    component.onDateFieldChange('created', 'to', '2026-11-20T08:00');
    httpMock.expectNone(r => r.url.includes('/api/saved-queries'));
    fixture.detectChanges();

    expect(component.createdRangeInvalid()).toBeTrue();
    expect(fixture.nativeElement.querySelector('.nb-range-error')).not.toBeNull();

    component.swapDateRange('created');
    const swappedReq = httpMock.expectOne(r => r.method === 'GET' && r.url.includes('/api/saved-queries'));
    expect(swappedReq.request.params.get('createdFrom')).toBeTruthy();
    expect(swappedReq.request.params.get('createdTo')).toBeTruthy();
    swappedReq.flush({ items: [sample], total: 1 });
    expect(component.createdRangeInvalid()).toBeFalse();
  });

  it('dynamically syntax-highlights SQL and counts lines while editing a saved query', () => {
    component.openEdit(sample);
    expect(component.editDialogVisible()).toBeTrue();
    expect(component.editSqlTokens().some(t => t.kind === 'k' && t.text === 'SELECT')).toBeTrue();
    expect(component.editSqlTokens().some(t => t.kind === 's' && t.text === "'DELIVERED'")).toBeTrue();

    component.editSql.set("-- top rows\nSELECT 42\nFROM orders");
    expect(component.editSqlLineCount()).toBe(3);
    expect(component.editSqlLineNumbers()).toBe('1\n2\n3');
    expect(component.editSqlTokens().some(t => t.kind === 'c' && t.text === '-- top rows')).toBeTrue();
    expect(component.editSqlTokens().some(t => t.kind === 'n' && t.text === '42')).toBeTrue();
  });

  it('uses accessible group/button semantics in workbench list and closes saved drawer when jumping to Reports', () => {
    const el: HTMLElement = fixture.nativeElement;
    const listGroup = el.querySelector('.sq-list-items');
    expect(listGroup?.getAttribute('role')).toBe('group');
    const itemBtn = el.querySelector('.sq-item');
    expect(itemBtn?.getAttribute('role')).toBeNull();
    expect(itemBtn?.getAttribute('aria-pressed')).toBe('true');
    expect(itemBtn?.getAttribute('aria-current')).toBe('true');

    const layout = TestBed.inject(LayoutService);
    const reports = TestBed.inject(ReportService);
    reports.capabilities.set({
      enabled: true,
      formats: ['csv', 'xlsx'],
      maxRows: 500_000,
      maxBytes: 134_217_728,
      anonymousAllowed: false,
      callerAllowed: true
    });
    service.drawerOpen.set(true);

    component.openReportsForQuery(sample);

    expect(service.drawerOpen()).toBeFalse();
    expect(reports.drawerOpen()).toBeTrue();
    expect(reports.savedQueryId()).toBe('sq-1');
    expect(layout.view()).toBe('reports');

    httpMock
      .expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports'))
      .flush({ items: [], total: 0 });
  });
});
