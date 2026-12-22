import { Component, effect, inject, input, model, output, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { DialogModule } from 'primeng/dialog';
import { TableModule } from 'primeng/table';
import { TagModule } from 'primeng/tag';
import { ButtonModule } from 'primeng/button';
import { PaginatorModule, PaginatorState } from 'primeng/paginator';
import { ScheduleService } from '../../core/services/schedule.service';
import { LayoutService } from '../../core/services/layout.service';
import { Schedule, ScheduleRun } from '../../core/models/saved-query.models';

type TagSeverity = 'success' | 'info' | 'warn' | 'danger' | 'secondary' | 'contrast';

@Component({
  selector: 'nabeh-schedule-runs-dialog',
  standalone: true,
  imports: [CommonModule, DialogModule, TableModule, TagModule, ButtonModule, PaginatorModule],
  templateUrl: './schedule-runs-dialog.component.html',
  styleUrls: ['./schedule-runs-dialog.component.scss']
})
export class ScheduleRunsDialogComponent {
  readonly schedule = input<Schedule | null>(null);
  readonly visible = model(false);
  /** Bumped by the page after Run now so an open dialog reloads. */
  readonly refreshToken = input(0);
  readonly reportOpened = output<string>();

  private readonly schedules = inject(ScheduleService);
  private readonly layout = inject(LayoutService);
  private request = 0;
  private shownId: string | null = null;

  readonly items = signal<ScheduleRun[]>([]);
  readonly loading = signal(false);
  readonly page = signal(0);
  readonly size = signal(10);
  readonly total = signal(0);

  constructor() {
    effect(() => {
      const row = this.schedule();
      const open = this.visible();
      this.refreshToken();
      if (!open || !row) {
        this.shownId = null;
        return;
      }
      if (this.shownId !== row.scheduleId) {
        this.shownId = row.scheduleId;
        if (this.page() !== 0) {
          this.page.set(0);
          return;
        }
      }
      this.fetch(row.scheduleId, this.page(), this.size());
    });
  }

  onPage(event: PaginatorState): void {
    const nextPage = event.page ?? 0;
    const nextSize = event.rows ?? this.size();
    if (nextPage === this.page() && nextSize === this.size()) return;
    this.page.set(nextPage);
    this.size.set(nextSize);
  }

  when(instant: string | null | undefined): string {
    if (!instant) return '—';
    const zone = this.schedule()?.timezone || 'UTC';
    return this.layout.formatDateTime(instant, {
      day: 'numeric',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
      timeZone: zone
    });
  }

  outcome(run: ScheduleRun): { label: string; severity: TagSeverity } {
    if (run.outcome.startsWith('SKIPPED')) return { label: 'Skipped', severity: 'secondary' };
    if (run.reportStatus === 'QUEUED' || run.reportStatus === 'GENERATING') return { label: 'Running', severity: 'info' };
    if (run.reportStatus === 'READY' || run.outcome === 'ADMITTED') return { label: 'Ready', severity: 'success' };
    return { label: 'Failed', severity: 'danger' };
  }

  private fetch(scheduleId: string, page: number, size: number): void {
    const request = ++this.request;
    this.loading.set(true);
    this.schedules.runs(scheduleId, page, size).subscribe({
      next: response => {
        if (request !== this.request) return;
        this.loading.set(false);
        this.items.set(response.items);
        this.total.set(response.total ?? response.items.length);
      },
      error: () => {
        if (request !== this.request) return;
        this.loading.set(false);
        this.items.set([]);
        this.total.set(0);
      }
    });
  }
}
