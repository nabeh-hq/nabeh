import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { provideTransloco, TranslocoService } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { ConfirmationService, MessageService } from 'primeng/api';
import { ReportsPageComponent } from './reports-page.component';
import { ReportService } from '../../core/services/report.service';
import { ReportStatusResponse } from '../../core/models/report.models';

describe('ReportsPageComponent', () => {
  let fixture: ComponentFixture<ReportsPageComponent>;
  let component: ReportsPageComponent;
  let service: ReportService;
  let httpMock: HttpTestingController;

  const sampleReady: ReportStatusResponse = {
    reportId: 'rep-10',
    question: 'Monthly payment methods',
    format: 'xlsx',
    status: 'READY',
    progressStage: 'DONE',
    rowCount: 4200,
    byteSize: 512000,
    estimatedScanRows: 4200,
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
    expiresAt: new Date(Date.now() + 5 * 86_400_000).toISOString(),
    errorCode: null,
    errorMessage: null,
    statusUrl: '/nabeh/api/reports/rep-10',
    downloadUrl: '/nabeh/api/reports/rep-10/download',
    savedQueryId: 'sq-1',
    origin: 'SAVED'
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ReportsPageComponent],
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

    service = TestBed.inject(ReportService);
    httpMock = TestBed.inject(HttpTestingController);
    service.capabilities.set({
      enabled: true,
      formats: ['csv', 'xlsx'],
      maxRows: 500_000,
      maxBytes: 134_217_728,
      anonymousAllowed: false,
      callerAllowed: true
    });
    service.reports.set([sampleReady]);
    service.drawerOpen.set(true);
    service.total.set(1);
    service.summary.set({
      totalCount: 1,
      activeCount: 0,
      readyCount: 1,
      readyBytes: 512000,
      expiringSoonCount: 0,
      failedCount: 0
    });

    fixture = TestBed.createComponent(ReportsPageComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('renders KPI cards, date-grouped artifact feed without Feed/Compact toggle, and slide-over inspector', () => {
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('.rep-kpi-card').length).toBe(4);
    expect(el.querySelector('.rep-format-emblem.xlsx')).not.toBeNull();
    expect(el.textContent).toContain('Monthly payment methods');
    expect(el.querySelector('.nb-head-actions .nb-seg')).toBeNull();

    component.openInspector(sampleReady);
    fixture.detectChanges();
    const dlg = el.querySelector('#rep-inspector-dialog') as HTMLDialogElement;
    expect(dlg.open).toBeTrue();
    expect(dlg.textContent).toContain('rep-10');
    component.closeInspector();
  });

  it('syncs KPI cards 1:1 with status and expiry filters and shows clickable filter chips', () => {
    component.toggleKpi('READY');
    const req1 = httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports'));
    expect(req1.request.params.get('status')).toBe('READY');
    req1.flush({
      items: [sampleReady],
      total: 1,
      summary: { totalCount: 1, activeCount: 0, readyCount: 1, readyBytes: 512000, expiringSoonCount: 0, failedCount: 0 }
    });

    component.toggleKpi('SOON');
    const req2 = httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports'));
    expect(req2.request.params.get('status')).toBe('READY');
    expect(req2.request.params.get('expiry')).toBe('soon');
    req2.flush({
      items: [],
      total: 0,
      summary: { totalCount: 1, activeCount: 0, readyCount: 1, readyBytes: 512000, expiringSoonCount: 0, failedCount: 0 }
    });
    fixture.detectChanges();

    expect(service.activeFilterCount()).toBe(2);
    expect(component.activeChips().map(c => c.key)).toEqual(['status', 'expiry']);
    const chipsText = fixture.nativeElement.querySelector('.nb-fd-chips-row')?.textContent ?? '';
    expect(chipsText).toContain('Status:');
    expect(chipsText).toContain('Ready');
    expect(chipsText).toContain('TTL:');
    expect(chipsText).toContain('Expiring ≤ 24h');
  });

  it('applies row presets and recovers from inverted row ranges via swap', () => {
    component.applyRowPreset('md');
    const presetReq = httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports'));
    expect(presetReq.request.params.get('minRows')).toBe('10000');
    expect(presetReq.request.params.get('maxRows')).toBe('100000');
    presetReq.flush({ items: [sampleReady], total: 1 });
    expect(component.currentRowPreset()).toBe('md');

    component.onNumberFilterChange('minRows', 200000);
    expect(component.rowsRangeInvalid()).toBeTrue();

    component.swapRowsRange();
    const swappedReq = httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports'));
    expect(swappedReq.request.params.get('minRows')).toBe('100000');
    expect(swappedReq.request.params.get('maxRows')).toBe('200000');
    swappedReq.flush({ items: [sampleReady], total: 1 });
    expect(component.rowsRangeInvalid()).toBeFalse();
  });

  it('shows Expired status in inspector for expired READY reports and clears negative number filters', fakeAsync(() => {
    const expiredReady: ReportStatusResponse = {
      ...sampleReady,
      reportId: 'rep-expired',
      expiresAt: new Date(Date.now() - 60_000).toISOString()
    };
    service.reports.set([sampleReady, expiredReady]);
    fixture.detectChanges();

    component.openInspector(expiredReady);
    fixture.detectChanges();
    const dlg = fixture.nativeElement.querySelector('#rep-inspector-dialog') as HTMLDialogElement;
    expect(dlg.textContent).toContain('Expired');
    component.closeInspector();

    service.minRows.set(100);
    component.onNumberFilterChange('minRows', -5);
    tick(250);
    expect(service.minRows()).toBeNull();
    const req = httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports'));
    expect(req.request.params.get('minRows')).toBeNull();
    req.flush({ items: [sampleReady], total: 1 });
  }));
});
