import { ApplicationRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { provideTransloco, TranslocoService } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { ConfirmationService, MessageService } from 'primeng/api';
import { AppComponent } from './app';
import { ThemeService } from './core/services/theme.service';
import { ReportService } from './core/services/report.service';
import { CsrfService } from './core/services/csrf.service';
import { CsvExportService } from './core/services/csv-export.service';
import { ChatService } from './core/services/chat.service';
import { SchemaService } from './core/services/schema.service';
import { isArabic } from './shared/directives/arabic.directive';

describe('AppComponent', () => {
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AppComponent],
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
  });

  it('should create the app', () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    expect(app).toBeTruthy();
  });

  it('should detect Arabic text accurately', () => {
    expect(isArabic('ما هو عدد السجلات؟')).toBeTrue();
    expect(isArabic('Total records by category')).toBeFalse();
    expect(isArabic('Records for أحمد')).toBeTrue();
    expect(isArabic('')).toBeFalse();
    expect(isArabic(null)).toBeFalse();
  });

  it('should toggle themes via ThemeService', () => {
    const themeService = TestBed.inject(ThemeService);
    themeService.setTheme('light');
    expect(themeService.currentTheme()).toBe('light');

    themeService.toggleTheme();
    expect(themeService.currentTheme()).toBe('dark');

    themeService.toggleTheme();
    expect(themeService.currentTheme()).toBe('light');
  });

  it('should format CSRF headers via CsrfService', () => {
    const csrfService = TestBed.inject(CsrfService);
    const headers = csrfService.getHeaders({ 'X-Custom': 'test' });
    expect(headers['Content-Type']).toBe('application/json');
    expect(headers['X-Custom']).toBe('test');
  });

  it('should start a new chat and submit question on verified question selected', async () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    const chatService = TestBed.inject(ChatService);
    spyOn(chatService, 'startNewChatWithQuestion').and.returnValue(Promise.resolve());
    spyOn(app.layout, 'showChat');

    await app.onVerifiedQuestionSelected('What are top customers?');

    expect(app.layout.showChat).toHaveBeenCalledWith('ask');
    expect(chatService.startNewChatWithQuestion).toHaveBeenCalledWith('What are top customers?');
  });

  it('should reset chat and submit in chatService.startNewChatWithQuestion', async () => {
    const chatService = TestBed.inject(ChatService);
    spyOn(chatService, 'startNewChat');
    spyOn(chatService, 'submitQuestion').and.returnValue(Promise.resolve());

    await chatService.startNewChatWithQuestion('Show total sales');

    expect(chatService.startNewChat).toHaveBeenCalled();
    expect(chatService.submitQuestion).toHaveBeenCalledWith('Show total sales');
  });

  it('should ignore empty question in chatService.startNewChatWithQuestion', async () => {
    const chatService = TestBed.inject(ChatService);
    spyOn(chatService, 'startNewChat');
    spyOn(chatService, 'submitQuestion');

    await chatService.startNewChatWithQuestion('   ');

    expect(chatService.startNewChat).not.toHaveBeenCalled();
    expect(chatService.submitQuestion).not.toHaveBeenCalled();
  });

  it('should switch to dedicated Saved Queries and Reports pages via LayoutService', () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    fixture.detectChanges();

    app.layout.showSaved();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('nabeh-saved-queries-page')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('nabeh-reports-page')).toBeNull();

    app.layout.showReports();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('nabeh-reports-page')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('nabeh-saved-queries-page')).toBeNull();
  });

  it('should clear drawerOpen flags when leaving Saved Queries or Reports views', () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    fixture.detectChanges();

    app.savedQueryService.drawerOpen.set(true);
    fixture.detectChanges();
    expect(app.layout.view()).toBe('saved');

    app.savedQueryService.closeDrawer();
    app.reportService.openInspector('rep-1');
    fixture.detectChanges();
    expect(app.layout.view()).toBe('reports');
    expect(app.savedQueryService.drawerOpen()).toBeFalse();

    app.layout.showChat('ask');
    fixture.detectChanges();
    expect(app.layout.view()).toBe('chat');
    expect(app.reportService.drawerOpen()).toBeFalse();
  });

  it('should open a new ask chat and fill the chat input when clicking Ask about this table in Catalog', () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    const chatService = TestBed.inject(ChatService);
    const schemaService = TestBed.inject(SchemaService);
    fixture.detectChanges();

    schemaService.schema.set({
      catalog: 'retail',
      dialect: 'H2',
      tables: [{ name: 'orders', columns: [] }],
      verifiedQueries: []
    });
    schemaService.isLoading.set(false);

    const previousId = chatService.conversationId();
    chatService.messages.set([{ id: 'u1', role: 'user', text: 'Old question', timestamp: new Date() }]);
    chatService.serverTitle.set('Old chat');
    chatService.olderMessageId.set('msg-0');
    chatService.composerLocked.set(true);
    spyOn(chatService, 'submitQuestion');

    app.layout.showCatalog();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('app-catalog')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('nabeh-chat-input')).toBeNull();

    const askButton = fixture.nativeElement.querySelector('app-catalog .detail-title button') as HTMLButtonElement;
    expect(askButton).not.toBeNull();
    askButton.click();
    fixture.detectChanges();
    TestBed.inject(ApplicationRef).tick();

    expect(app.layout.view()).toBe('chat');
    expect(app.layout.panel()).toBe('ask');
    expect(chatService.conversationId()).not.toBe(previousId);
    expect(chatService.messages().length).toBe(1);
    expect(chatService.messages()[0].role).toBe('welcome');
    expect(chatService.serverTitle()).toBeNull();
    expect(chatService.olderMessageId()).toBeNull();
    expect(chatService.composerLocked()).toBeFalse();
    expect(chatService.submitQuestion).not.toHaveBeenCalled();
    expect(chatService.draftQuestion()).toBe('Show the latest 10 orders');
    expect(chatService.pendingDraftFocus()).toBe(0);

    const textarea = fixture.nativeElement.querySelector('textarea#prompt') as HTMLTextAreaElement;
    expect(textarea).not.toBeNull();
    expect(textarea.value).toBe('Show the latest 10 orders');
    expect(textarea.disabled).toBeFalse();
    expect(document.activeElement).toBe(textarea);

    const submitButton = fixture.nativeElement.querySelector('nabeh-chat-input button[type="submit"]') as HTMLButtonElement;
    expect(submitButton).not.toBeNull();
    expect(submitButton.disabled).toBeFalse();
  });

  it('should close mobile sidebar overlay and prefill chat input onAskAboutTable in narrow layout', () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    fixture.detectChanges();

    app.layout.narrow.set(true);
    app.layout.showCatalog();
    fixture.detectChanges();

    app.onAskAboutTable('Show the latest 10 orders');
    fixture.detectChanges();

    expect(app.layout.view()).toBe('chat');
    expect(app.layout.mobileOpen()).toBeFalse();
    const textarea = fixture.nativeElement.querySelector('textarea#prompt') as HTMLTextAreaElement;
    expect(textarea.value).toBe('Show the latest 10 orders');
  });

  it('should stop active stream and clear stale history and draft state in chatService.startNewChat', () => {
    const chatService = TestBed.inject(ChatService);
    chatService.isStreaming.set(true);
    chatService.olderMessageId.set('msg-9');
    chatService.stageLog.set([{ stage: 'PLAN', detail: 'Planning' }]);
    chatService.setDraftQuestion('stale draft');
    spyOn(chatService, 'stop');

    chatService.startNewChat();

    expect(chatService.stop).toHaveBeenCalled();
    expect(chatService.olderMessageId()).toBeNull();
    expect(chatService.stageLog()).toEqual([]);
    expect(chatService.draftQuestion()).toBe('');
    expect(chatService.pendingDraftFocus()).toBe(0);
  });

  it('should show ready-report attention count on the Reports rail icon and clear it on visit', () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    app.reportService.capabilities.set({
      enabled: true,
      formats: ['csv', 'xlsx'],
      maxRows: 500_000,
      maxBytes: 134_217_728,
      anonymousAllowed: false,
      callerAllowed: true
    });
    fixture.detectChanges();

    // Active-only state shows the subtle activity dot, not a numeric count.
    app.reportService.summary.set({
      totalCount: 1,
      activeCount: 1,
      readyCount: 0,
      readyBytes: 0,
      expiringSoonCount: 0,
      failedCount: 0
    });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('nabeh-rail .rail-count')).toBeNull();
    expect(fixture.nativeElement.querySelector('nabeh-rail .rail-dot')).not.toBeNull();

    // Session-ready reports needing attention display the numeric badge.
    app.reportService.readyAttentionIds.set(new Set(['rep-a', 'rep-b']));
    app.reportService.status.set('FAILED');
    fixture.detectChanges();
    const badge = fixture.nativeElement.querySelector('nabeh-rail .rail-count.ready') as HTMLElement;
    expect(badge).not.toBeNull();
    expect(badge.textContent?.trim()).toBe('2');

    // Clicking the Reports rail button opens Reports, clears the badge, and resets excluding status filters.
    const reportsBtn = Array.from(fixture.nativeElement.querySelectorAll('nabeh-rail button')).find(
      (btn: any) => btn.textContent?.includes('Reports')
    ) as HTMLButtonElement;
    expect(reportsBtn).toBeTruthy();
    reportsBtn.click();
    fixture.detectChanges();

    expect(app.layout.view()).toBe('reports');
    expect(app.reportService.readyAttentionCount()).toBe(0);
    expect(app.reportService.status()).toBe('all');
    expect(fixture.nativeElement.querySelector('nabeh-rail .rail-count.ready')).toBeNull();
  });

  it('opens shell report dialog with autoDownload when ?download= query param is present and strips param', () => {
    const originalUrl = window.location.pathname + window.location.search + window.location.hash;
    window.history.replaceState({}, '', '?download=rep-123');
    try {
      const reportService = TestBed.inject(ReportService);
      const openSpy = spyOn(reportService, 'openReportDialog');
      const replaceSpy = spyOn(window.history, 'replaceState').and.callThrough();

      const fixture = TestBed.createComponent(AppComponent);
      fixture.detectChanges();

      expect(fixture.componentInstance.layout.view()).toBe('chat');
      expect(openSpy).toHaveBeenCalledWith('rep-123', '', true);
      expect(replaceSpy).toHaveBeenCalled();
      expect(window.location.search).toBe('');
    } finally {
      window.history.replaceState({}, '', originalUrl);
    }
  });

  it('mounts only one shell ScheduleReportDialogComponent even when viewing Schedules', () => {
    const fixture = TestBed.createComponent(AppComponent);
    const app = fixture.componentInstance;
    fixture.detectChanges();

    app.layout.showSchedules();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelectorAll('nabeh-schedule-report-dialog').length).toBe(1);
  });
});
