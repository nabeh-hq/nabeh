import { Component, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslocoPipe } from '@jsverse/transloco';
import { ButtonModule } from 'primeng/button';
import { ChatService } from '../../core/services/chat.service';
import { LayoutService } from '../../core/services/layout.service';
import { ReportService } from '../../core/services/report.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { ScheduleService } from '../../core/services/schedule.service';
import { IconComponent } from '../icon/icon.component';

@Component({
  selector: 'nabeh-rail',
  standalone: true,
  imports: [CommonModule, ButtonModule, TranslocoPipe, IconComponent],
  templateUrl: './rail.component.html',
  styleUrls: ['./rail.component.scss']
})
export class RailComponent {
  readonly layout = inject(LayoutService);
  readonly savedQueryService = inject(SavedQueryService);
  readonly reportService = inject(ReportService);
  private readonly chatService = inject(ChatService);
  private readonly schedules = inject(ScheduleService);

  ask(): void {
    this.savedQueryService.closeDrawer();
    this.reportService.closeDrawer();
    this.layout.showChat('ask');
  }

  catalog(): void {
    this.savedQueryService.closeDrawer();
    this.reportService.closeDrawer();
    this.layout.showCatalog();
  }

  saved(): void {
    this.reportService.closeDrawer();
    this.savedQueryService.openDrawer();
    this.layout.showSaved();
  }

  scheduled(): void {
    this.savedQueryService.closeDrawer();
    this.reportService.closeDrawer();
    this.schedules.savedQueryId.set(null);
    this.schedules.page.set(0);
    this.layout.showSchedules();
    this.schedules.refresh();
  }

  reportsTooltip(): string {
    const ready = this.reportService.readyAttentionCount();
    if (ready > 0) {
      return ready === 1
        ? '1 ready report needs your attention'
        : `${ready} ready reports need your attention`;
    }
    const active = this.reportService.activeCount();
    if (active > 0) {
      return active === 1 ? '1 report generating' : `${active} reports generating`;
    }
    return 'Reports';
  }

  reports(): void {
    this.savedQueryService.closeDrawer();
    this.reportService.savedQueryId.set(null);
    this.reportService.inspectorReportId.set(null);
    this.reportService.highlightedId.set(null);
    this.reportService.page.set(0);
    if (
      this.reportService.readyAttentionCount() > 0 &&
      this.reportService.status() !== 'all' &&
      this.reportService.status() !== 'READY'
    ) {
      this.reportService.status.set('all');
    }
    if (this.reportService.drawerOpen()) {
      this.reportService.markReportsViewed();
      this.reportService.refresh();
    } else {
      this.reportService.openDrawer();
    }
    this.layout.showReports();
  }

  setup(): void {
    this.savedQueryService.closeDrawer();
    this.reportService.closeDrawer();
    this.layout.showSetup();
  }

  newChat(): void {
    this.chatService.startNewChat();
    this.ask();
  }
}
