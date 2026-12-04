import { Component, EventEmitter, Input, Output, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ButtonModule } from 'primeng/button';
import { DialogModule } from 'primeng/dialog';
import { InputTextModule } from 'primeng/inputtext';
import { LayoutService } from '../../core/services/layout.service';
import { SchemaService } from '../../core/services/schema.service';
import { ThemeService } from '../../core/services/theme.service';
import { ChatService } from '../../core/services/chat.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { ReportService } from '../../core/services/report.service';
import { ScheduleService } from '../../core/services/schedule.service';

@Component({
  selector: 'nabeh-command-palette',
  standalone: true,
  imports: [CommonModule, FormsModule, ButtonModule, DialogModule, InputTextModule],
  templateUrl: './command-palette.component.html',
  styleUrls: ['./command-palette.component.scss']
})
export class CommandPaletteComponent {
  readonly layout = inject(LayoutService);
  readonly schemaService = inject(SchemaService);
  readonly themeService = inject(ThemeService);
  readonly savedQueryService = inject(SavedQueryService);
  readonly reportService = inject(ReportService);
  private readonly schedules = inject(ScheduleService);
  private readonly chatService = inject(ChatService);

  @Output() fillQuestion = new EventEmitter<string>();
  @Output() verifiedSelected = new EventEmitter<string>();
  @Output() openCatalog = new EventEmitter<string>();

  readonly query = signal('');

  matches(text: string): boolean {
    const q = this.query().trim().toLowerCase();
    return !q || text.toLowerCase().includes(q);
  }

  newChat(): void {
    this.chatService.startNewChat();
    this.layout.showChat('ask');
    this.close();
  }

  toggleTheme(): void {
    this.themeService.cyclePreference();
    this.close();
  }

  ask(question: string): void {
    this.layout.showChat('ask');
    this.fillQuestion.emit(question);
    this.close();
  }

  askVerified(question: string): void {
    this.layout.showChat('ask');
    this.verifiedSelected.emit(question);
    this.close();
  }

  openTable(name: string): void {
    this.schemaService.selectTable(name);
    this.openCatalog.emit(name);
    this.close();
  }

  openSavedQueries(): void {
    this.reportService.closeDrawer();
    this.savedQueryService.openDrawer();
    this.layout.showSaved();
    this.close();
  }

  openSchedules(): void {
    this.savedQueryService.closeDrawer();
    this.reportService.closeDrawer();
    this.schedules.savedQueryId.set(null);
    this.schedules.page.set(0);
    this.layout.showSchedules();
    this.schedules.refresh();
    this.close();
  }

  openReports(): void {
    this.savedQueryService.closeDrawer();
    this.reportService.savedQueryId.set(null);
    this.reportService.inspectorReportId.set(null);
    this.reportService.highlightedId.set(null);
    this.reportService.page.set(0);
    if (this.reportService.drawerOpen()) {
      this.reportService.refresh();
    } else {
      this.reportService.openDrawer();
    }
    this.layout.showReports();
    this.close();
  }

  close(): void {
    this.query.set('');
    this.layout.paletteOpen.set(false);
  }
}
