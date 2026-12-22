import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { HttpHeaders, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { provideTransloco } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { Popover } from 'primeng/popover';
import { MessageService } from 'primeng/api';
import { NotificationPopoverComponent } from './notification-popover.component';
import { NotificationService } from '../../core/services/notification.service';
import { ReportService } from '../../core/services/report.service';
import { LayoutService } from '../../core/services/layout.service';
import { NotificationItem } from '../../core/models/notification.models';

describe('NotificationPopoverComponent', () => {
  let fixture: ComponentFixture<NotificationPopoverComponent>;
  let component: NotificationPopoverComponent;
  let notifications: NotificationService;
  let reports: ReportService;
  let layout: LayoutService;
  let httpMock: HttpTestingController;

  const sampleItems: NotificationItem[] = [
    {
      notificationId: 'ntf-1',
      eventType: 'REPORT_READY',
      scheduleId: 'sch-1',
      savedQueryId: 'sq-1',
      reportId: 'rep-42',
      title: 'Daily Sales ready',
      message: 'Generated CSV (1,200 rows)',
      read: false,
      readAt: null,
      createdAt: new Date().toISOString(),
      expiresAt: new Date(Date.now() + 86_400_000).toISOString()
    },
    {
      notificationId: 'ntf-2',
      eventType: 'SCHEDULE_PAUSED',
      scheduleId: 'sch-2',
      savedQueryId: 'sq-1',
      reportId: null,
      title: 'Weekly Sync paused',
      message: 'Paused after consecutive failures',
      read: false,
      readAt: null,
      createdAt: new Date().toISOString(),
      expiresAt: new Date(Date.now() + 86_400_000).toISOString()
    }
  ];

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [NotificationPopoverComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideAnimationsAsync(),
        provideTransloco({ config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' } }),
        provideTranslocoMessageformat(),
        MessageService
      ]
    }).compileComponents();

    notifications = TestBed.inject(NotificationService);
    reports = TestBed.inject(ReportService);
    layout = TestBed.inject(LayoutService);
    httpMock = TestBed.inject(HttpTestingController);

    fixture = TestBed.createComponent(NotificationPopoverComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('formats unread badge including 99+ cap', () => {
    expect(component.badgeText()).toBe('');

    notifications.unreadCount.set(7);
    fixture.detectChanges();
    expect(component.badgeText()).toBe('7');

    notifications.unreadCount.set(100);
    fixture.detectChanges();
    expect(component.badgeText()).toBe('99+');
  });

  it('loads feed, marks read on click, marks all read, and dismisses items', () => {
    notifications.capabilities.set({
      enabled: true,
      inAppEnabled: true,
      emailEnabled: true,
      allowCustomRecipient: false,
      resolvedEmail: 'alice@corp.com'
    });

    const popoverStub = { toggle: jasmine.createSpy('toggle'), hide: jasmine.createSpy('hide') } as unknown as Popover;
    component.toggle(new MouseEvent('click'), popoverStub);

    const feedReq = httpMock.expectOne(req => req.url.includes('/api/notifications') && req.method === 'GET');
    feedReq.flush({
      page: 0,
      size: 20,
      total: 2,
      totalPages: 1,
      unreadCount: 2,
      items: sampleItems
    });
    expect(notifications.items().length).toBe(2);
    expect(notifications.unreadCount()).toBe(2);

    // Click REPORT_READY notification -> marks read + opens shell report dialog from chat view
    layout.showChat();
    const openSpy = spyOn(reports, 'openReportDialog');
    component.openItem(sampleItems[0], popoverStub);
    const readReq = httpMock.expectOne(req => req.url.endsWith('/api/notifications/ntf-1/read') && req.method === 'POST');
    readReq.flush(null);

    expect(popoverStub.hide).toHaveBeenCalled();
    expect(openSpy).toHaveBeenCalledWith('rep-42', '', true);
    expect(notifications.unreadCount()).toBe(1);
    expect(notifications.items()[0].read).toBeTrue();

    // Dismiss remaining unread item
    const dismissEvent = new MouseEvent('click');
    const stopSpy = spyOn(dismissEvent, 'stopPropagation');
    component.dismiss(sampleItems[1], dismissEvent);
    expect(stopSpy).toHaveBeenCalled();
    const delReq = httpMock.expectOne(req => req.url.endsWith('/api/notifications/ntf-2') && req.method === 'DELETE');
    delReq.flush(null);
    expect(notifications.items().length).toBe(1);
    expect(notifications.unreadCount()).toBe(0);

    // Mark all read
    notifications.items.set(sampleItems.map(i => ({ ...i, read: false })));
    notifications.unreadCount.set(2);
    component.markAllRead();
    const readAllReq = httpMock.expectOne(req => req.url.endsWith('/api/notifications/read-all') && req.method === 'POST');
    readAllReq.flush({ updated: 2 });
    expect(notifications.unreadCount()).toBe(0);
    expect(notifications.items().every(i => i.read)).toBeTrue();
  });

  it('halts polling on 401 or HTML login redirect', fakeAsync(() => {
    notifications.loadCapabilities();
    httpMock.expectOne(req => req.url.endsWith('/api/notifications/capabilities')).flush({
      enabled: true,
      inAppEnabled: true,
      emailEnabled: false,
      allowCustomRecipient: false
    });
    httpMock.expectOne(req => req.url.endsWith('/api/notifications/unread-count')).flush({ unreadCount: 1 });

    // Next 30s tick returns 401 -> halts polling
    tick(30_000);
    httpMock.expectOne(req => req.url.endsWith('/api/notifications/unread-count')).flush(null, {
      status: 401,
      statusText: 'Unauthorized'
    });
    expect(notifications.pollingHalted()).toBeTrue();

    tick(60_000);
    httpMock.expectNone(req => req.url.endsWith('/api/notifications/unread-count'));

    // Also halts when server responds 200 with HTML login page
    notifications.loadCapabilities();
    httpMock.expectOne(req => req.url.endsWith('/api/notifications/capabilities')).flush('<html>Login</html>', {
      status: 200,
      statusText: 'OK',
      headers: new HttpHeaders({ 'Content-Type': 'text/html' })
    });
    expect(notifications.pollingHalted()).toBeTrue();
  }));
});
