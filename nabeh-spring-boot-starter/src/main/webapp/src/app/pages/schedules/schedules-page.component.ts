import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { ConfirmationService } from 'primeng/api';
import { ButtonModule } from 'primeng/button';
import { IconFieldModule } from 'primeng/iconfield';
import { InputIconModule } from 'primeng/inputicon';
import { InputTextModule } from 'primeng/inputtext';
import { MessageModule } from 'primeng/message';
import { MultiSelectModule } from 'primeng/multiselect';
import { PaginatorModule, PaginatorState } from 'primeng/paginator';
import { TableModule } from 'primeng/table';
import { TagModule } from 'primeng/tag';
import { TooltipModule } from 'primeng/tooltip';
import { ScheduleService } from '../../core/services/schedule.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { ReportService } from '../../core/services/report.service';
import { LayoutService } from '../../core/services/layout.service';
import { Schedule } from '../../core/models/saved-query.models';
import { ScheduleDialogComponent } from '../../components/schedule-dialog/schedule-dialog.component';
import { ScheduleRunsDialogComponent } from '../../components/schedule-runs-dialog/schedule-runs-dialog.component';

type TagSeverity = 'success' | 'info' | 'warn' | 'danger' | 'secondary' | 'contrast';

interface ScheduleColumn {
  field: string;
  header: string;
  width: string;
  sortable?: boolean;
}

@Component({
  selector: 'nabeh-schedules-page',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    ButtonModule,
    IconFieldModule,
    InputIconModule,
    InputTextModule,
    MessageModule,
    MultiSelectModule,
    PaginatorModule,
    TableModule,
    TagModule,
    TooltipModule,
    TranslocoPipe,
    ScheduleDialogComponent,
    ScheduleRunsDialogComponent
  ],
  templateUrl: './schedules-page.component.html',
  styleUrls: ['./schedules-page.component.scss']
})
export class SchedulesPageComponent implements OnInit {
  readonly schedules = inject(ScheduleService);
  private readonly savedQueries = inject(SavedQueryService);
  private readonly reportService = inject(ReportService);
  private readonly layout = inject(LayoutService);
  private readonly confirmation = inject(ConfirmationService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  readonly editing = signal<Schedule | null>(null);
  readonly dialogOpen = signal(false);
  readonly runningId = signal<string | null>(null);
  readonly runsSchedule = signal<Schedule | null>(null);
  readonly runsOpen = signal(false);
  readonly runsTick = signal(0);

  readonly columns: ScheduleColumn[] = [
    { field: 'name', header: 'schedules.colName', width: '14rem' },
    { field: 'state', header: 'schedules.colState', width: '7.5rem', sortable: false },
    { field: 'kind', header: 'schedules.colKind', width: '8.5rem' },
    { field: 'summary', header: 'schedules.colWhen', width: '14rem' },
    { field: 'savedQueryName', header: 'schedules.colSavedQuery', width: '16rem' },
    { field: 'format', header: 'schedules.colFormat', width: '7rem' },
    { field: 'timezone', header: 'schedules.colTimezone', width: '12rem' },
    { field: 'nextFireAt', header: 'schedules.colNextRun', width: '12rem' },
    { field: 'lastRunAt', header: 'schedules.colLastRun', width: '12rem' }
  ];

  readonly localizedColumns = computed<ScheduleColumn[]>(() => {
    this.layout.locale();
    return this.columns.map(col => ({ ...col, header: this.t(col.header, {}, col.field) }));
  });

  readonly shown = signal<ScheduleColumn[]>([...this.columns]);
  readonly pinned = signal<string[]>(['name']);

  readonly tableColumns = computed(() => {
    this.layout.locale();
    const pin = new Set(this.pinned());
    const visible = new Set(this.shown().map(column => column.field));
    const order = this.columns
      .filter(column => visible.has(column.field))
      .map(col => ({ ...col, header: this.t(col.header, {}, col.field) }));
    return [
      ...order.filter(column => pin.has(column.field)),
      ...order.filter(column => !pin.has(column.field))
    ];
  });

  t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const value = this.transloco.translate(key, params);
    return value && value !== key ? value : fallback;
  }

  private filterTimer: ReturnType<typeof setTimeout> | null = null;

  ngOnInit(): void {
    this.schedules.refresh();
  }

  onFilter(value: string): void {
    this.schedules.filter.set(value);
    this.schedules.page.set(0);
    if (this.filterTimer) clearTimeout(this.filterTimer);
    this.filterTimer = setTimeout(() => this.schedules.refresh(), 250);
  }

  onPage(event: PaginatorState): void {
    const nextPage = event.page ?? 0;
    const nextSize = event.rows ?? this.schedules.size();
    if (nextPage === this.schedules.page() && nextSize === this.schedules.size()) return;
    this.schedules.page.set(nextPage);
    this.schedules.size.set(nextSize);
    this.schedules.refresh();
  }

  clearQueryFilter(): void {
    this.schedules.savedQueryId.set(null);
    this.schedules.page.set(0);
    this.schedules.refresh();
  }

  showColumns(next: ScheduleColumn[]): void {
    const picked = next.length ? next : this.columns.filter(column => column.field === 'name');
    this.shown.set(picked);
  }

  isPinned(field: string): boolean {
    return this.pinned().includes(field);
  }

  togglePin(field: string, event: Event): void {
    event.stopPropagation();
    event.preventDefault();
    this.pinned.update(list => list.includes(field) ? list.filter(item => item !== field) : [...list, field]);
  }

  openRuns(row: Schedule): void {
    this.runsSchedule.set(row);
    this.runsOpen.set(true);
  }

  status(row: Schedule): { label: string; severity: TagSeverity } {
    if (row.paused) return { label: this.t('schedules.statusPaused', {}, 'Paused'), severity: 'warn' };
    if (!row.enabled && row.kind === 'ONCE' && row.lastOutcome === 'ADMITTED') {
      return { label: this.t('schedules.statusRan', {}, 'Ran'), severity: 'success' };
    }
    if (!row.enabled) return { label: this.t('schedules.statusOff', {}, 'Off'), severity: 'secondary' };
    return { label: this.t('schedules.statusOn', {}, 'On'), severity: 'success' };
  }

  when(instant: string | null | undefined, zone: string): string {
    if (!instant) return '—';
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

  openSaved(row: Schedule): void {
    this.savedQueries.openDrawer(row.savedQueryId);
    this.layout.showSaved();
  }

  openReport(row: Schedule, reportId: string): void {
    this.reportService.openReportDialog(reportId, row.name, false);
  }

  notificationTooltip(row: Schedule): string {
    const notif = row.notifications;
    if (!notif?.emailEnabled) return '';
    const target = notif.emailAddress
      ? this.t('schedules.emailTargetWithAddress', { address: notif.emailAddress }, `Email (${notif.emailAddress})`)
      : this.t('schedules.emailTarget', {}, 'Email');
    const events = notif.events?.length ? notif.events.join(', ') : this.t('schedules.noEvents', {}, 'none');
    return this.t('schedules.emailTooltip', { target, events }, `${target} · Events: ${events}`);
  }

  edit(row: Schedule): void {
    this.editing.set(row);
    this.dialogOpen.set(true);
  }

  run(row: Schedule): void {
    this.openRuns(row);
    this.runningId.set(row.scheduleId);
    this.schedules.runNow(row.scheduleId).subscribe({
      next: () => {
        this.runningId.set(null);
        this.runsTick.update(value => value + 1);
      },
      error: () => {
        this.runningId.set(null);
        this.runsTick.update(value => value + 1);
      }
    });
  }

  showRunReport(reportId: string): void {
    const row = this.runsSchedule();
    if (row) this.openReport(row, reportId);
  }

  remove(row: Schedule): void {
    this.confirmation.confirm({
      message: this.t('schedules.deleteConfirm', { name: row.name }, `Delete “${row.name}”? Generated files stay until they expire.`),
      header: this.t('schedules.deleteTitle', {}, 'Delete schedule'),
      icon: 'pi pi-trash',
      acceptButtonStyleClass: 'p-button-danger',
      rejectButtonStyleClass: 'p-button-text',
      accept: () => this.schedules.remove(row.scheduleId).subscribe()
    });
  }
}
