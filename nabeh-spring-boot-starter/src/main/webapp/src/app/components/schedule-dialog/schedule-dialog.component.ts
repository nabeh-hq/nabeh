import { Component, effect, inject, input, model, signal, untracked } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { ButtonModule } from 'primeng/button';
import { CheckboxModule } from 'primeng/checkbox';
import { DatePickerModule } from 'primeng/datepicker';
import { DialogModule } from 'primeng/dialog';
import { InputTextModule } from 'primeng/inputtext';
import { SelectModule } from 'primeng/select';
import { SelectButtonModule } from 'primeng/selectbutton';
import { ToggleSwitchModule } from 'primeng/toggleswitch';
import { LayoutService } from '../../core/services/layout.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { ScheduleService } from '../../core/services/schedule.service';
import { NotificationService } from '../../core/services/notification.service';
import { SavedQuery, Schedule, SchedulePreview, ScheduleRequest } from '../../core/models/saved-query.models';
import { ScheduleNotificationEvent } from '../../core/models/notification.models';
import { ReportFormat } from '../../core/models/report.models';

type Preset = 'DAILY' | 'WEEKDAYS' | 'WEEKLY' | 'MONTHLY';
type Kind = 'ONCE' | 'RECURRING';

const WEEK = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN'] as const;
const ZONE_CHOICES = [
  'UTC', 'Africa/Cairo', 'Europe/London', 'Europe/Paris', 'America/New_York',
  'America/Chicago', 'America/Los_Angeles', 'Asia/Dubai', 'Asia/Kolkata',
  'Asia/Singapore', 'Asia/Tokyo', 'Australia/Sydney', 'US/Eastern'
];

@Component({
  selector: 'nabeh-schedule-dialog',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    ButtonModule,
    CheckboxModule,
    DatePickerModule,
    DialogModule,
    InputTextModule,
    SelectModule,
    SelectButtonModule,
    ToggleSwitchModule,
    TranslocoPipe
  ],
  templateUrl: './schedule-dialog.component.html',
  styleUrls: ['./schedule-dialog.component.scss']
})
export class ScheduleDialogComponent {
  readonly query = input<SavedQuery | null>(null);
  readonly schedule = input<Schedule | null>(null);
  readonly defaultName = input<string | null>(null);
  readonly visible = model(false);

  readonly savedQueryService = inject(SavedQueryService);
  readonly notificationService = inject(NotificationService);
  readonly layout = inject(LayoutService);
  private readonly schedules = inject(ScheduleService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  readonly week = WEEK;
  readonly kindOptions = [
    { label: 'Once', value: 'ONCE' as Kind },
    { label: 'Recurring', value: 'RECURRING' as Kind }
  ];
  readonly presetOptions = [
    { label: 'Daily', value: 'DAILY' as Preset },
    { label: 'Weekdays', value: 'WEEKDAYS' as Preset },
    { label: 'Weekly', value: 'WEEKLY' as Preset },
    { label: 'Monthly', value: 'MONTHLY' as Preset }
  ];
  readonly weekOptions = WEEK.map(day => ({ label: day, value: day }));
  selectedDays: string[] = ['MON', 'TUE', 'WED', 'THU', 'FRI'];
  readonly saving = signal(false);
  readonly preview = signal<SchedulePreview | null>(null);
  readonly previewError = signal<string | null>(null);
  readonly zones = signal<string[]>(ZONE_CHOICES);

  name = '';
  nameTouched = false;
  enabled = true;
  kind: Kind = 'RECURRING';
  format: ReportFormat = 'csv';
  preset: Preset = 'WEEKDAYS';
  time = '08:00';
  timezone = 'UTC';
  dayOfMonth = 1;
  advanced = '';
  runAtLocal = '';
  /** Stable objects. A fresh Date on every check makes the date picker emit forever and freeze the page. */
  timeDate = timeToDate('08:00');
  runAtDate: Date | null = null;
  monthDays = Array.from({ length: 28 }, (_, index) => index + 1);
  notifyEmailEnabled = false;
  notifyEmailAddress = '';
  notifyLocale = '';
  notifyEvents: ScheduleNotificationEvent[] = ['READY', 'FAILED', 'PAUSED'];

  constructor() {
    this.savedQueryService.schedulePreviews.subscribe(result => {
      this.preview.set(result.preview);
      this.previewError.set(result.error);
      if (!this.nameTouched && result.preview?.summary && !this.schedule()) {
        this.name = result.preview.summary;
      }
    });
    effect(() => {
      if (!this.visible()) return;
      this.hydrate(this.schedule(), this.query());
    });
  }

  editing(): boolean {
    return this.schedule() != null;
  }

  formatOptions(): { label: string; value: ReportFormat }[] {
    const formats = this.savedQueryService.capabilities()?.formats ?? ['csv'];
    return formats.map(format => ({
      label: format === 'xlsx' ? 'Excel (.xlsx)' : 'Full CSV (.csv)',
      value: format as ReportFormat
    }));
  }

  zoneOptions(): { label: string; value: string }[] {
    return this.zones().map(zone => ({ label: zone, value: zone }));
  }

  notifyLocaleOptions(): { label: string; value: string }[] {
    const defaultLabel = this.transloco?.translate('schedule.notifyLocaleDefault');
    const resolvedDefault = defaultLabel && defaultLabel !== 'schedule.notifyLocaleDefault' ? defaultLabel : 'Default';
    return [
      { label: resolvedDefault, value: '' },
      ...this.layout.availableLocales().map(loc => ({ label: `${loc.nativeName} (${loc.tag})`, value: loc.tag }))
    ];
  }

  onNameInput(): void {
    this.nameTouched = true;
  }

  onFormChange(): void {
    this.savedQueryService.queueSchedulePreview(this.payload(true));
  }

  save(): void {
    const favorite = this.query();
    const existing = this.schedule();
    const savedQueryId = existing?.savedQueryId ?? favorite?.savedQueryId;
    if (!savedQueryId || this.saving() || !this.name.trim()) return;
    this.saving.set(true);
    this.previewError.set(null);
    const body = this.payload(this.enabled);
    body.name = this.name.trim();
    body.format = this.format;
    if (this.notificationService.enabled()) {
      body.notifications = {
        emailEnabled: this.notifyEmailEnabled,
        events: [...this.notifyEvents],
        emailAddress: this.allowCustomRecipient() ? this.notifyEmailAddress.trim() : null,
        notifyLocale: this.notifyLocale.trim() || null
      };
    }
    const request = existing
      ? this.schedules.patch(existing.scheduleId, body)
      : this.schedules.create(savedQueryId, body);
    request.subscribe({
      next: () => {
        this.saving.set(false);
        this.visible.set(false);
        this.savedQueryService.refresh();
      },
      error: (error: unknown) => {
        this.saving.set(false);
        this.previewError.set(this.schedules.errorDetail(error));
      }
    });
  }

  onDays(next: string[]): void {
    this.selectedDays = [...next];
    this.onFormChange();
  }

  setTime(value: Date | null): void {
    if (!value) return;
    const next = `${String(value.getHours()).padStart(2, '0')}:${String(value.getMinutes()).padStart(2, '0')}`;
    if (next === this.time) return;
    this.time = next;
    this.timeDate = value;
    this.onFormChange();
  }

  setRunAt(value: Date | null): void {
    const next = value ? formatLocal(value) : '';
    if (next === this.runAtLocal) return;
    this.runAtLocal = next;
    this.runAtDate = value;
    this.onFormChange();
  }

  ttlDays(): number {
    return this.savedQueryService.capabilities()?.reportTtlDays ?? 7;
  }

  allowCustomRecipient(): boolean {
    return this.notificationService.capabilities()?.allowCustomRecipient === true;
  }

  resolvedEmail(): string | null {
    return this.notificationService.capabilities()?.resolvedEmail || null;
  }

  canUseEmail(): boolean {
    if (!this.notificationService.emailEnabled()) return false;
    return this.allowCustomRecipient() || Boolean(this.resolvedEmail());
  }

  hasEvent(event: ScheduleNotificationEvent): boolean {
    return this.notifyEvents.includes(event);
  }

  toggleEvent(event: ScheduleNotificationEvent, checked: boolean): void {
    if (checked) {
      if (!this.notifyEvents.includes(event)) {
        this.notifyEvents = [...this.notifyEvents, event];
      }
    } else {
      this.notifyEvents = this.notifyEvents.filter(item => item !== event);
    }
  }

  private hydrate(schedule: Schedule | null, query: SavedQuery | null): void {
    const presetName = (schedule?.name ?? untracked(() => this.defaultName())?.trim() ?? '').slice(0, 120);
    this.nameTouched = schedule != null || presetName.length > 0;
    this.name = presetName;
    this.enabled = schedule ? schedule.enabled : true;
    this.kind = schedule?.kind ?? 'RECURRING';
    this.format = this.preferred(schedule?.format ?? query?.format ?? 'csv');
    this.timezone = this.acceptedZone(schedule?.timezone);
    this.advanced = '';
    this.preset = 'WEEKDAYS';
    this.time = '08:00';
    this.timeDate = timeToDate(this.time);
    this.selectedDays = ['MON', 'TUE', 'WED', 'THU', 'FRI'];
    this.dayOfMonth = 1;
    this.runAtLocal = '';
    this.runAtDate = null;
    this.preview.set(null);
    this.previewError.set(null);
    const notif = schedule?.notifications;
    this.notifyEmailEnabled = notif ? notif.emailEnabled : false;
    this.notifyEmailAddress = notif?.emailAddress ?? (this.resolvedEmail() ?? '');
    this.notifyLocale = notif?.notifyLocale ?? '';
    this.notifyEvents = notif?.events ? [...notif.events] : ['READY', 'FAILED', 'PAUSED'];
    if (schedule?.kind === 'RECURRING' && schedule.cron) this.applyCron(schedule.cron);
    if (schedule?.kind === 'ONCE' && schedule.runAt) {
      this.runAtLocal = toLocalInput(schedule.runAt, schedule.timezone);
      this.runAtDate = this.runAtLocal ? new Date(this.runAtLocal) : null;
    }
    this.rememberZone(this.timezone);
    this.onFormChange();
  }

  private preferred(format: string): ReportFormat {
    const options = this.formatOptions();
    if (options.some(option => option.value === format)) return format as ReportFormat;
    return options[0]?.value ?? 'csv';
  }

  private applyCron(cron: string): void {
    const parts = cron.trim().split(/\s+/);
    if (parts.length !== 5) {
      this.advanced = cron;
      return;
    }
    const [minute, hour, dayOfMonth, month, dayOfWeek] = parts;
    if (!/^\d{1,2}$/.test(minute) || !/^\d{1,2}$/.test(hour) || month !== '*') {
      this.advanced = cron;
      return;
    }
    this.time = `${hour.padStart(2, '0')}:${minute.padStart(2, '0')}`;
    this.timeDate = timeToDate(this.time);
    if (dayOfMonth === '*' && (dayOfWeek === '*' || dayOfWeek === '?')) {
      this.preset = 'DAILY';
      return;
    }
    if (dayOfMonth === '*' && dayOfWeek.toUpperCase() === 'MON-FRI') {
      this.preset = 'WEEKDAYS';
      return;
    }
    if (dayOfMonth === '*' && /^[A-Za-z]{3}(,[A-Za-z]{3})*$/.test(dayOfWeek)) {
      this.preset = 'WEEKLY';
      this.selectedDays = dayOfWeek.toUpperCase().split(',');
      return;
    }
    if ((dayOfWeek === '*' || dayOfWeek === '?') && /^\d{1,2}$/.test(dayOfMonth)) {
      this.preset = 'MONTHLY';
      this.dayOfMonth = Number(dayOfMonth);
      return;
    }
    this.advanced = cron;
  }

  private payload(enabled: boolean): ScheduleRequest {
    if (this.kind === 'ONCE') {
      return { enabled, kind: 'ONCE', timezone: this.timezone, format: this.format, runAt: this.runAtLocal };
    }
    const cron = this.advanced.trim();
    if (cron) {
      return { enabled, kind: 'RECURRING', timezone: this.timezone, format: this.format, cron };
    }
    const request: ScheduleRequest = {
      enabled, kind: 'RECURRING', timezone: this.timezone, format: this.format, preset: this.preset, time: this.time
    };
    if (this.preset === 'WEEKLY') request.daysOfWeek = WEEK.filter(day => this.selectedDays.includes(day));
    if (this.preset === 'MONTHLY') request.dayOfMonth = this.dayOfMonth;
    return request;
  }

  private acceptedZone(stored: string | null | undefined): string {
    const browser = browserZone();
    const candidate = stored && stored.trim() ? stored.trim() : browser;
    this.rememberZone(candidate);
    this.rememberZone(browser);
    return candidate || 'UTC';
  }

  private rememberZone(zone: string): void {
    if (!zone || this.zones().includes(zone)) return;
    this.zones.update(zones => [zone, ...zones]);
  }
}

function browserZone(): string {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  } catch {
    return 'UTC';
  }
}

function timeToDate(time: string): Date {
  const [hour, minute] = time.split(':').map(Number);
  const date = new Date();
  date.setHours(hour || 0, minute || 0, 0, 0);
  return date;
}

function formatLocal(value: Date): string {
  const pad = (part: number) => String(part).padStart(2, '0');
  return `${value.getFullYear()}-${pad(value.getMonth() + 1)}-${pad(value.getDate())}T${pad(value.getHours())}:${pad(value.getMinutes())}`;
}

function toLocalInput(instant: string, zone: string): string {
  try {
    const parts = new Intl.DateTimeFormat('en-CA', {
      timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit',
      hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
    }).formatToParts(new Date(instant));
    const pick = (type: string) => parts.find(part => part.type === type)?.value ?? '';
    return `${pick('year')}-${pick('month')}-${pick('day')}T${pick('hour')}:${pick('minute')}`;
  } catch {
    return '';
  }
}
