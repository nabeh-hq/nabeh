import { Component, HostListener, OnInit, effect, inject, untracked } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ButtonModule } from 'primeng/button';
import { ConfirmDialogModule } from 'primeng/confirmdialog';
import { ToastModule } from 'primeng/toast';
import { SidebarComponent } from './components/sidebar/sidebar.component';
import { NavbarComponent } from './components/navbar/navbar.component';
import { ChatMessagesComponent } from './components/chat-messages/chat-messages.component';
import { ChatInputComponent } from './components/chat-input/chat-input.component';
import { RailComponent } from './components/rail/rail.component';
import { CommandPaletteComponent } from './components/command-palette/command-palette.component';
import { ScheduleReportDialogComponent } from './components/schedule-report-dialog/schedule-report-dialog.component';
import { CatalogComponent } from './pages/catalog/catalog.component';
import { SetupComponent } from './pages/setup/setup.component';
import { SchedulesPageComponent } from './pages/schedules/schedules-page.component';
import { SavedQueriesPageComponent } from './pages/saved-queries/saved-queries-page.component';
import { ReportsPageComponent } from './pages/reports/reports-page.component';
import { SchemaService } from './core/services/schema.service';
import { ReportService } from './core/services/report.service';
import { SavedQueryService } from './core/services/saved-query.service';
import { NotificationService } from './core/services/notification.service';
import { LayoutService } from './core/services/layout.service';
import { ChatService } from './core/services/chat.service';

@Component({
  selector: 'nabeh-root',
  standalone: true,
  imports: [
    CommonModule,
    ButtonModule,
    ToastModule,
    ConfirmDialogModule,
    RailComponent,
    SidebarComponent,
    NavbarComponent,
    ChatMessagesComponent,
    ChatInputComponent,
    CommandPaletteComponent,
    ScheduleReportDialogComponent,
    CatalogComponent,
    SetupComponent,
    SchedulesPageComponent,
    SavedQueriesPageComponent,
    ReportsPageComponent
  ],
  templateUrl: './app.html',
  styleUrls: ['./app.scss']
})
export class AppComponent implements OnInit {
  private readonly schemaService = inject(SchemaService);
  readonly reportService = inject(ReportService);
  readonly savedQueryService = inject(SavedQueryService);
  readonly notificationService = inject(NotificationService);
  readonly layout = inject(LayoutService);
  readonly chatService = inject(ChatService);

  constructor() {
    effect(() => {
      const saved = this.savedQueryService.drawerOpen();
      const reports = this.reportService.drawerOpen();
      untracked(() => {
        if (saved) this.layout.showSaved();
        else if (reports) this.layout.showReports();
      });
    });

    effect(() => {
      const view = this.layout.view();
      untracked(() => {
        if (view === 'reports') {
          this.reportService.markReportsViewed();
        }
        if (view !== 'saved' && this.savedQueryService.drawerOpen()) {
          this.savedQueryService.closeDrawer();
        }
        if (view !== 'reports' && this.reportService.drawerOpen()) {
          this.reportService.closeDrawer();
        }
      });
    });
  }

  ngOnInit(): void {
    this.schemaService.loadSchema();
    this.reportService.loadCapabilities();
    this.savedQueryService.loadCapabilities();
    this.notificationService.loadCapabilities();
    this.consumeDownloadQueryParam();
  }

  private consumeDownloadQueryParam(): void {
    if (typeof window === 'undefined') return;
    const params = new URLSearchParams(window.location.search);
    const reportId = params.get('download');
    if (reportId && /^[A-Za-z0-9_-]{1,64}$/.test(reportId)) {
      window.history.replaceState({}, '', window.location.pathname);
      this.reportService.openReportDialog(reportId, '', true);
    }
  }

  @HostListener('document:keydown', ['$event'])
  onKeydown(event: KeyboardEvent): void {
    if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
      event.preventDefault();
      this.layout.togglePalette();
    }
  }

  onQuestionSelected(question: string): void {
    this.layout.showChat('ask');
    this.fillQuestion(question);
  }

  onAskAboutTable(question: string): void {
    this.chatService.startNewChat();
    this.layout.showChat('ask');
    if (this.layout.narrow() && this.layout.mobileOpen()) {
      this.layout.closePanel();
    }
    this.fillQuestion(question);
  }

  async onVerifiedQuestionSelected(question: string): Promise<void> {
    this.layout.showChat('ask');
    if (this.layout.narrow() && this.layout.mobileOpen()) {
      this.layout.closePanel();
    }
    this.chatService.clearDraftQuestion();
    await this.chatService.startNewChatWithQuestion(question);
  }

  fillQuestion(question: string): void {
    this.chatService.setDraftQuestion(question);
  }
}
