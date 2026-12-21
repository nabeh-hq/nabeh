import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { ConfirmationService, MessageService } from 'primeng/api';
import { ScheduleReportDialogComponent } from './schedule-report-dialog.component';
import { ReportService } from '../../core/services/report.service';
import { ReportStatusResponse } from '../../core/models/report.models';

describe('ScheduleReportDialogComponent', () => {
  let fixture: ComponentFixture<ScheduleReportDialogComponent>;
  let component: ScheduleReportDialogComponent;
  let reportService: ReportService;
  let httpMock: HttpTestingController;

  const baseReport: ReportStatusResponse = {
    reportId: 'rep-7',
    question: 'Weekly Revenue',
    format: 'csv',
    status: 'READY',
    progressStage: 'DONE',
    rowCount: 150,
    byteSize: 4096,
    estimatedScanRows: 150,
    createdAt: '2026-12-13T08:00:00Z',
    updatedAt: '2026-12-13T08:00:05Z',
    expiresAt: '2026-12-20T08:00:05Z',
    errorCode: null,
    errorMessage: null,
    statusUrl: '/nabeh/api/reports/rep-7',
    downloadUrl: '/nabeh/api/reports/rep-7/download',
    savedQueryId: 'sq-1',
    origin: 'SCHEDULE'
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ScheduleReportDialogComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideAnimationsAsync(),
        MessageService,
        ConfirmationService
      ]
    }).compileComponents();

    reportService = TestBed.inject(ReportService);
    httpMock = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ScheduleReportDialogComponent);
    component = fixture.componentInstance;
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('auto-downloads once per reportId without closing dialog and hides blank Schedule row', () => {
    const downloadSpy = spyOn(reportService, 'downloadInPlace');

    fixture.componentRef.setInput('reportId', 'rep-7');
    fixture.componentRef.setInput('scheduleName', '');
    fixture.componentRef.setInput('autoDownload', true);
    fixture.componentRef.setInput('visible', true);
    fixture.detectChanges();

    const req = httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports/rep-7'));
    req.flush(baseReport);
    fixture.detectChanges();

    expect(downloadSpy).toHaveBeenCalledTimes(1);
    expect(downloadSpy).toHaveBeenCalledWith(baseReport, false);
    expect(component.visible()).toBeTrue();

    const dts = Array.from(document.querySelectorAll('dt')).map(el => el.textContent?.trim());
    expect(dts).not.toContain('Schedule');

    // Subsequent visibilitychange / re-detect must not trigger a duplicate auto-download
    document.dispatchEvent(new Event('visibilitychange'));
    fixture.detectChanges();
    expect(downloadSpy).toHaveBeenCalledTimes(1);
  });

  it('polls every 3 seconds while report is active and stops on terminal status', fakeAsync(() => {
    fixture.componentRef.setInput('reportId', 'rep-8');
    fixture.componentRef.setInput('scheduleName', 'Daily Sales');
    fixture.componentRef.setInput('autoDownload', false);
    fixture.componentRef.setInput('visible', true);
    fixture.detectChanges();

    const running: ReportStatusResponse = {
      ...baseReport,
      reportId: 'rep-8',
      status: 'QUEUED',
      progressStage: 'QUEUED'
    };
    httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports/rep-8')).flush(running);
    fixture.detectChanges();

    const text = (fixture.nativeElement.textContent || document.body.textContent || '');
    expect(text).toContain('Daily Sales');

    tick(3000);
    httpMock.expectOne(r => r.method === 'GET' && r.url.endsWith('/api/reports/rep-8')).flush({
      ...running,
      status: 'READY',
      progressStage: 'DONE'
    });
    fixture.detectChanges();

    tick(6000);
    httpMock.expectNone(r => r.url.endsWith('/api/reports/rep-8'));
  }));
});
