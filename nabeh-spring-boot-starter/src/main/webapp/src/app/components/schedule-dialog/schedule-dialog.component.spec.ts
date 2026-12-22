import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { provideTransloco } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { ConfirmationService, MessageService } from 'primeng/api';
import { ScheduleDialogComponent } from './schedule-dialog.component';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { ScheduleService } from '../../core/services/schedule.service';
import { NotificationService } from '../../core/services/notification.service';
import { SavedQuery } from '../../core/models/saved-query.models';

describe('ScheduleDialogComponent', () => {
  let fixture: ComponentFixture<ScheduleDialogComponent>;
  let component: ScheduleDialogComponent;
  let savedQueryService: SavedQueryService;
  let notificationService: NotificationService;
  let httpMock: HttpTestingController;

  const sampleQuery: SavedQuery = {
    savedQueryId: 'sq-1',
    name: 'Orders summary',
    sql: 'SELECT COUNT(*) FROM orders',
    format: 'csv',
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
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

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ScheduleDialogComponent],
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

    savedQueryService = TestBed.inject(SavedQueryService);
    notificationService = TestBed.inject(NotificationService);
    httpMock = TestBed.inject(HttpTestingController);
    spyOn(savedQueryService, 'queueSchedulePreview');
    spyOn(savedQueryService, 'refresh');
    spyOn(TestBed.inject(ScheduleService), 'refresh');

    savedQueryService.capabilities.set({
      enabled: true,
      canSave: true,
      canRun: true,
      anonymous: false,
      scope: 'tenant',
      formats: ['csv', 'xlsx'],
      scheduling: true,
      reportTtlDays: 7
    });

    fixture = TestBed.createComponent(ScheduleDialogComponent);
    component = fixture.componentInstance;
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('defaults create notifications to email=false, omits per-schedule In-App toggle, and hides email events until enabled', () => {
    notificationService.capabilities.set({
      enabled: true,
      inAppEnabled: true,
      emailEnabled: true,
      allowCustomRecipient: false,
      resolvedEmail: 'alice@corp.com'
    });

    fixture.componentRef.setInput('query', sampleQuery);
    fixture.componentRef.setInput('schedule', null);
    fixture.componentRef.setInput('visible', true);
    fixture.detectChanges();

    expect(component.notifyEmailEnabled).toBeFalse();
    expect(component.notifyEvents).toEqual(['READY', 'FAILED', 'PAUSED']);
    expect(document.querySelector('#schedule-notify-in-app')).toBeNull();
    expect(document.querySelector('.notify-events')).toBeNull();

    component.notifyEmailEnabled = true;
    fixture.detectChanges();
    expect(document.querySelector('.notify-events')).not.toBeNull();
  });

  it('gates custom recipient input and email usability based on capabilities', () => {
    notificationService.capabilities.set({
      enabled: true,
      inAppEnabled: true,
      emailEnabled: true,
      allowCustomRecipient: false,
      resolvedEmail: null
    });

    fixture.componentRef.setInput('query', sampleQuery);
    fixture.componentRef.setInput('visible', true);
    fixture.detectChanges();

    expect(component.canUseEmail()).toBeFalse();
    expect(document.querySelector('input[type="email"]')).toBeNull();

    notificationService.capabilities.set({
      enabled: true,
      inAppEnabled: true,
      emailEnabled: true,
      allowCustomRecipient: true,
      resolvedEmail: 'alice@corp.com'
    });
    fixture.detectChanges();

    expect(component.canUseEmail()).toBeTrue();
    expect(document.querySelector('input[type="email"]')).not.toBeNull();
  });

  it('submits notifications preferences on save', () => {
    notificationService.capabilities.set({
      enabled: true,
      inAppEnabled: true,
      emailEnabled: true,
      allowCustomRecipient: true,
      resolvedEmail: 'alice@corp.com'
    });

    fixture.componentRef.setInput('query', sampleQuery);
    fixture.componentRef.setInput('schedule', null);
    fixture.componentRef.setInput('visible', true);
    fixture.detectChanges();

    component.name = 'Daily Ops Report';
    component.notifyEmailEnabled = true;
    component.notifyEmailAddress = 'ops@corp.com';
    component.toggleEvent('PAUSED', false);

    component.save();

    const post = httpMock.expectOne(
      r => r.method === 'POST' && r.url.endsWith('/api/saved-queries/sq-1/schedules')
    );
    expect(post.request.body.notifications).toEqual({
      emailEnabled: true,
      events: ['READY', 'FAILED'],
      emailAddress: 'ops@corp.com',
      notifyLocale: null
    });
    post.flush({
      scheduleId: 'sch-new',
      savedQueryId: 'sq-1',
      name: 'Daily Ops Report',
      format: 'csv',
      kind: 'RECURRING',
      timezone: 'UTC',
      enabled: true,
      consecutiveFailures: 0,
      createdAt: '2026-12-13T08:00:00Z',
      updatedAt: '2026-12-13T08:00:00Z'
    });
    expect(component.visible()).toBeFalse();
  });

  it('submits empty string instead of null when clearing a custom recipient email', () => {
    notificationService.capabilities.set({
      enabled: true,
      inAppEnabled: true,
      emailEnabled: true,
      allowCustomRecipient: true,
      resolvedEmail: 'alice@corp.com'
    });

    fixture.componentRef.setInput('query', null);
    fixture.componentRef.setInput('schedule', {
      scheduleId: 'sch-1',
      savedQueryId: 'sq-1',
      name: 'Daily Ops Report',
      format: 'csv',
      kind: 'RECURRING',
      enabled: true,
      paused: false,
      cron: '0 8 * * *',
      timezone: 'UTC',
      summary: 'Daily at 08:00',
      consecutiveFailures: 0,
      mine: true,
      notifications: {
        emailEnabled: true,
        events: ['READY', 'FAILED'],
        emailAddress: 'ops@corp.com'
      }
    });
    fixture.componentRef.setInput('visible', true);
    fixture.detectChanges();

    component.notifyEmailEnabled = false;
    component.notifyEmailAddress = '   ';
    component.save();

    const patch = httpMock.expectOne(r => r.method === 'PATCH' && r.url.endsWith('/api/schedules/sch-1'));
    expect(patch.request.body.notifications).toEqual({
      emailEnabled: false,
      events: ['READY', 'FAILED'],
      emailAddress: '',
      notifyLocale: null
    });
    patch.flush({
      scheduleId: 'sch-1',
      savedQueryId: 'sq-1',
      name: 'Daily Ops Report',
      format: 'csv',
      kind: 'RECURRING',
      enabled: true,
      paused: false,
      timezone: 'UTC',
      summary: 'Daily at 08:00',
      consecutiveFailures: 0,
      mine: true
    });
    expect(component.visible()).toBeFalse();
  });
});
