import { Component, DestroyRef, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { Subscription } from 'rxjs';
import { ConfirmationService } from 'primeng/api';
import { ButtonModule } from 'primeng/button';
import { DialogModule } from 'primeng/dialog';
import { InputTextModule } from 'primeng/inputtext';
import { MessageModule } from 'primeng/message';
import { PaginatorModule, PaginatorState } from 'primeng/paginator';
import { SelectModule } from 'primeng/select';
import { TagModule } from 'primeng/tag';
import { TooltipModule } from 'primeng/tooltip';
import {
  SavedQueryService,
  invalidSqlViolations,
  requestErrorDetail
} from '../../core/services/saved-query.service';
import { ReportService } from '../../core/services/report.service';
import { ScheduleService } from '../../core/services/schedule.service';
import { SchemaService } from '../../core/services/schema.service';
import { LayoutService } from '../../core/services/layout.service';
import { ReportFormat, ReportStatusResponse, isActiveReport } from '../../core/models/report.models';
import {
  SavedQuery,
  SavedQueryFacet,
  SavedQuerySort,
  SavedQueryViolation,
  Schedule,
  TimePreset,
  needsAttention
} from '../../core/models/saved-query.models';
import { ScheduleDialogComponent } from '../../components/schedule-dialog/schedule-dialog.component';
import { IconComponent } from '../../components/icon/icon.component';
import { SqlToken, highlightSql } from '../../shared/utils/sql-highlight';
import { formatShortLocalDateTime, isDateRangeInvalid } from '../../shared/utils/date-range';
import {
  closePopoverElement,
  handleFallbackPopoverToggle,
  installDialogLightDismissFallback,
  openPopoverElement,
  positionPopoverToTrigger,
  supportsNativePopover
} from '../../shared/utils/popover-dialog';

interface ActiveFilterChip {
  key: string;
  k: string;
  v: string;
  cls?: 'err' | 'warn' | '';
  target: string;
}

interface FilterOption<T extends string = string> {
  value: T;
  label: string;
  dot?: string;
}

@Component({
  selector: 'nabeh-saved-queries-page',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    ButtonModule,
    DialogModule,
    InputTextModule,
    MessageModule,
    PaginatorModule,
    SelectModule,
    TagModule,
    TooltipModule,
    TranslocoPipe,
    ScheduleDialogComponent,
    IconComponent
  ],
  templateUrl: './saved-queries-page.component.html',
  styleUrls: ['./saved-queries-page.component.scss']
})
export class SavedQueriesPageComponent {
  readonly savedQueryService = inject(SavedQueryService);
  readonly reportService = inject(ReportService);
  readonly schemaService = inject(SchemaService);
  private readonly schedules = inject(ScheduleService);
  private readonly layout = inject(LayoutService);
  private readonly confirmation = inject(ConfirmationService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly transloco = inject(TranslocoService, { optional: true });

  readonly searchInputRef = viewChild<ElementRef<HTMLInputElement>>('searchInput');
  readonly createdPopRef = viewChild<ElementRef<HTMLElement>>('createdPop');
  readonly createdTriggerRef = viewChild<ElementRef<HTMLButtonElement>>('createdTrigger');
  readonly formatPopRef = viewChild<ElementRef<HTMLElement>>('formatPop');
  readonly formatTriggerRef = viewChild<ElementRef<HTMLButtonElement>>('formatTrigger');
  readonly filterDrawerRef = viewChild<ElementRef<HTMLDialogElement>>('filterDrawer');

  readonly layoutMode = signal<'workbench' | 'gallery'>('workbench');
  readonly selectedId = signal<string | null>(null);
  readonly copiedSql = signal(false);

  readonly createdPopOpen = signal(false);
  readonly formatPopOpen = signal(false);
  readonly filterDrawerOpen = signal(false);
  readonly flashedSectionId = signal<string | null>(null);

  readonly linkedSchedules = signal<Schedule[]>([]);
  readonly linkedReports = signal<ReportStatusResponse[]>([]);
  readonly linkedLoading = signal(false);

  // Localized radio option descriptors
  get timePresetOptions(): readonly FilterOption<TimePreset>[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.presetAll', {}, 'Any time') },
      { value: '24h', label: this.t('saved.preset24h', {}, 'Last 24h') },
      { value: '7d', label: this.t('saved.preset7d', {}, 'Last 7 days') },
      { value: '30d', label: this.t('saved.preset30d', {}, 'Last 30 days') }
    ];
  }

  get formatPopOptions(): readonly FilterOption<'all' | ReportFormat>[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.allFormats', {}, 'All formats') },
      { value: 'csv', label: 'CSV (.csv)' },
      { value: 'xlsx', label: 'Excel (.xlsx)' }
    ];
  }

  get formatDrawerOptions(): readonly FilterOption<'all' | ReportFormat>[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.all', {}, 'All') },
      { value: 'csv', label: 'CSV' },
      { value: 'xlsx', label: 'XLSX' }
    ];
  }

  get ownershipOptions(): readonly FilterOption<'all' | 'mine'>[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.everyone', {}, 'Everyone') },
      { value: 'mine', label: this.t('saved.createdByMe', {}, 'Created by me') }
    ];
  }

  get scheduledOptions(): readonly FilterOption<'all' | 'yes' | 'no'>[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.all', {}, 'All') },
      { value: 'yes', label: this.t('saved.scheduled', {}, 'Scheduled') },
      { value: 'no', label: this.t('saved.manualOnly', {}, 'Manual only') }
    ];
  }

  get runStatusOptions(): readonly FilterOption[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.allStatuses', {}, 'All statuses') },
      { value: 'READY', label: this.t('saved.statusReady', {}, 'Ready'), dot: 'ok' },
      { value: 'GENERATING', label: this.t('saved.statusRunning', {}, 'Running'), dot: 'info' },
      { value: 'QUEUED', label: this.t('saved.statusQueued', {}, 'Queued'), dot: 'info' },
      { value: 'FAILED', label: this.t('saved.statusFailed', {}, 'Failed'), dot: 'err' },
      { value: 'ATTENTION', label: this.t('saved.needsAttention', {}, 'Needs attention'), dot: 'err' },
      { value: 'NEVER', label: this.t('saved.neverRun', {}, 'Never run'), dot: '' }
    ];
  }

  get redactedOptions(): readonly FilterOption<'all' | 'visible' | 'redacted'>[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.all', {}, 'All') },
      { value: 'visible', label: this.t('saved.visibleSql', {}, 'Visible SQL') },
      { value: 'redacted', label: this.t('saved.redacted', {}, 'Redacted') }
    ];
  }

  t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const value = this.transloco.translate(key, params);
    return value && value !== key ? value : fallback;
  }

  // Run dialog
  readonly runDialogVisible = signal(false);
  runTarget: SavedQuery | null = null;
  runFormat: ReportFormat = 'csv';

  // Schedule dialog
  readonly scheduleDialogVisible = signal(false);
  scheduleTarget: SavedQuery | null = null;

  // Edit dialog (with live syntax-highlighted SQL editor)
  readonly editDialogVisible = signal(false);
  readonly isSaving = signal(false);
  readonly editViolations = signal<SavedQueryViolation[]>([]);
  editTarget: SavedQuery | null = null;
  editName = '';
  editFormat: ReportFormat = 'csv';
  readonly editSql = signal('');

  readonly editSqlTokens = computed<SqlToken[]>(() => highlightSql(this.editSql()));
  readonly editSqlLineCount = computed(() => Math.max(1, this.editSql().split('\n').length));
  readonly editSqlLineNumbers = computed(() =>
    Array.from({ length: this.editSqlLineCount() }, (_, i) => i + 1).join('\n')
  );
  readonly editSqlTrailingFiller = computed(() => (this.editSql().endsWith('\n') ? ' ' : '\n'));

  readonly needsAttention = needsAttention;

  readonly selectedQuery = computed<SavedQuery | null>(() => {
    const items = this.savedQueryService.items();
    if (items.length === 0) return null;
    const currentId = this.selectedId();
    return items.find(item => item.savedQueryId === currentId) ?? items[0];
  });

  readonly selectedQueryId = computed(() => this.selectedQuery()?.savedQueryId ?? null);

  readonly selectedSqlTokens = computed<SqlToken[]>(() => {
    const query = this.selectedQuery();
    return query?.sql ? highlightSql(query.sql) : [];
  });

  readonly formatOptions = computed<{ label: string; value: ReportFormat }[]>(() => {
    this.layout.locale();
    const formats = this.savedQueryService.capabilities()?.formats ?? ['csv'];
    return formats.map(format => ({
      label: format === 'xlsx'
        ? this.t('saved.formatXlsxFull', {}, 'Excel (.xlsx)')
        : this.t('saved.formatCsvFull', {}, 'Full CSV (.csv)'),
      value: format as ReportFormat
    }));
  });

  // Composable top scope pills (1:1 synced with Slide-Over Drawer)
  readonly isMineQuickActive = computed(() => this.savedQueryService.ownership() === 'mine');
  readonly isScheduledQuickActive = computed(() => this.savedQueryService.scheduled() === 'yes');
  readonly isAttentionQuickActive = computed(() => this.savedQueryService.runStatus() === 'ATTENTION');
  readonly isAllQuickActive = computed(
    () => !this.isMineQuickActive() && !this.isScheduledQuickActive() && !this.isAttentionQuickActive()
  );

  // Trigger labels & range validation
  readonly createdButtonLabel = computed(() => {
    this.layout.locale();
    const preset = this.savedQueryService.createdPreset();
    if (preset !== 'all') return this.t('saved.lastPreset', { preset }, `Last ${preset}`);
    if (this.savedQueryService.createdFrom() || this.savedQueryService.createdTo()) {
      return this.t('saved.customDate', {}, 'Custom date');
    }
    return this.t('saved.created', {}, 'Created');
  });

  readonly formatButtonLabel = computed(() => {
    this.layout.locale();
    const fmt = this.savedQueryService.format();
    return fmt !== 'all'
      ? `${this.t('saved.chipFormat', {}, 'Format')}: ${fmt.toUpperCase()}`
      : this.t('saved.chipFormat', {}, 'Format');
  });

  readonly createdRangeInvalid = computed(() =>
    isDateRangeInvalid(this.savedQueryService.createdFrom(), this.savedQueryService.createdTo())
  );
  readonly updatedRangeInvalid = computed(() =>
    isDateRangeInvalid(this.savedQueryService.updatedFrom(), this.savedQueryService.updatedTo())
  );
  readonly lastRunRangeInvalid = computed(() =>
    isDateRangeInvalid(this.savedQueryService.lastRunFrom(), this.savedQueryService.lastRunTo())
  );

  readonly hasAnyFilterOrSearch = computed(
    () => this.savedQueryService.activeFilterCount() > 0 || Boolean(this.savedQueryService.filter().trim())
  );

  readonly activeChips = computed<ActiveFilterChip[]>(() => {
    this.layout.locale();
    const chips: ActiveFilterChip[] = [];
    const s = this.savedQueryService;
    if (s.filter().trim()) {
      chips.push({ key: 'q', k: this.t('saved.chipSearch', {}, 'Search'), v: `“${s.filter().trim()}”`, target: 'search' });
    }
    if (s.ownership() === 'mine') {
      chips.push({
        key: 'ownership',
        k: this.t('saved.chipOwner', {}, 'Owner'),
        v: this.t('saved.createdByMe', {}, 'Created by me'),
        target: 'drawer:sq-sec-owner'
      });
    }
    if (s.creator() !== 'all') {
      chips.push({ key: 'creator', k: this.t('saved.chipCreator', {}, 'Creator'), v: s.creator(), target: 'drawer:sq-sec-owner' });
    }
    if (s.createdActive()) {
      chips.push({
        key: 'created',
        k: this.t('saved.chipCreated', {}, 'Created'),
        v:
          s.createdPreset() !== 'all'
            ? this.t('saved.lastPreset', { preset: s.createdPreset() }, `Last ${s.createdPreset()}`)
            : `${formatShortLocalDateTime(s.createdFrom(), this.layout.formatLocale())} → ${formatShortLocalDateTime(s.createdTo(), this.layout.formatLocale())}`,
        target: 'pop:created'
      });
    }
    if (s.format() !== 'all') {
      chips.push({ key: 'format', k: this.t('saved.chipFormat', {}, 'Format'), v: s.format().toUpperCase(), target: 'pop:format' });
    }
    if (s.scheduled() !== 'all') {
      chips.push({
        key: 'scheduled',
        k: this.t('saved.chipSchedules', {}, 'Schedules'),
        v: s.scheduled() === 'yes' ? this.t('saved.hasSchedules', {}, 'Has schedules') : this.t('saved.manualOnly', {}, 'Manual only'),
        target: 'drawer:sq-sec-scheduled'
      });
    }
    if (s.runStatus() !== 'all') {
      const rs = s.runStatus();
      chips.push({
        key: 'runStatus',
        k: this.t('saved.chipLastRun', {}, 'Last run'),
        v: rs === 'ATTENTION' ? this.t('saved.needsAttention', {}, 'Needs attention') : rs === 'NEVER' ? this.t('saved.neverRun', {}, 'Never run') : rs,
        cls: rs === 'FAILED' || rs === 'ATTENTION' ? 'err' : '',
        target: 'drawer:sq-sec-runStatus'
      });
    }
    if (s.redacted() !== 'all') {
      chips.push({
        key: 'redacted',
        k: this.t('saved.chipSql', {}, 'SQL'),
        v: s.redacted() === 'visible' ? this.t('saved.visible', {}, 'Visible') : this.t('saved.redacted', {}, 'Redacted'),
        target: 'drawer:sq-sec-redacted'
      });
    }
    if (s.updatedActive()) {
      chips.push({
        key: 'updated',
        k: this.t('saved.chipUpdated', {}, 'Updated'),
        v:
          s.updatedPreset() !== 'all'
            ? this.t('saved.lastPreset', { preset: s.updatedPreset() }, `Last ${s.updatedPreset()}`)
            : `${formatShortLocalDateTime(s.updatedFrom(), this.layout.formatLocale())} → ${formatShortLocalDateTime(s.updatedTo(), this.layout.formatLocale())}`,
        target: 'drawer:sq-acc-updated'
      });
    }
    if (s.lastRunActive()) {
      chips.push({
        key: 'lastRun',
        k: this.t('saved.chipLastRun', {}, 'Last run'),
        v:
          s.lastRunPreset() !== 'all'
            ? this.t('saved.lastPreset', { preset: s.lastRunPreset() }, `Last ${s.lastRunPreset()}`)
            : `${formatShortLocalDateTime(s.lastRunFrom(), this.layout.formatLocale())} → ${formatShortLocalDateTime(s.lastRunTo(), this.layout.formatLocale())}`,
        target: 'drawer:sq-acc-lastrun'
      });
    }
    return chips;
  });

  readonly summaryReadout = computed(() => {
    this.layout.locale();
    const total = this.savedQueryService.total();
    const shown = this.savedQueryService.items().length;
    if (total === 0) return this.t('saved.summaryZero', {}, '0 queries');
    if (shown < total) return this.t('saved.summaryPartial', { shown, total }, `Showing ${shown} of ${total}`);
    return this.t('saved.summaryTotal', { total }, `${total} ${total === 1 ? 'query' : 'queries'}`);
  });

  readonly drawerApplyLabel = computed(() => {
    this.layout.locale();
    const total = this.savedQueryService.total();
    return this.t('saved.drawerShow', { total }, `Show ${total} ${total === 1 ? 'query' : 'queries'}`);
  });

  private linkedSeq = 0;
  private linkedSchedulesSub: Subscription | null = null;
  private linkedReportsSub: Subscription | null = null;
  private copyTimer: ReturnType<typeof setTimeout> | null = null;
  private flashTimer: ReturnType<typeof setTimeout> | null = null;
  private drawerFallbackCleanup: (() => void) | null = null;

  constructor() {
    const onGlobalKeydown = (event: KeyboardEvent): void => {
      if (event.isComposing || event.key !== '/' || event.ctrlKey || event.metaKey || event.altKey) return;
      const searchEl = this.searchInputRef()?.nativeElement;
      if (!searchEl || !searchEl.isConnected || searchEl.offsetParent === null) return;
      const active = document.activeElement as HTMLElement | null;
      const inField =
        active !== null &&
        (active.tagName === 'INPUT' ||
          active.tagName === 'TEXTAREA' ||
          active.tagName === 'SELECT' ||
          active.isContentEditable);
      if (inField || document.querySelector('dialog[open]') || document.querySelector('.p-dialog-mask')) {
        return;
      }
      event.preventDefault();
      searchEl.focus();
    };
    if (typeof document !== 'undefined') {
      document.addEventListener('keydown', onGlobalKeydown);
    }

    this.destroyRef.onDestroy(() => {
      if (typeof document !== 'undefined') {
        document.removeEventListener('keydown', onGlobalKeydown);
      }
      this.drawerFallbackCleanup?.();
      if (this.copyTimer) clearTimeout(this.copyTimer);
      if (this.flashTimer) clearTimeout(this.flashTimer);
      this.cancelLinkedRequests();
    });

    effect(() => {
      const dlg = this.filterDrawerRef()?.nativeElement;
      if (dlg && !this.drawerFallbackCleanup) {
        this.drawerFallbackCleanup = installDialogLightDismissFallback(dlg);
      }
    });

    effect(() => {
      const id = this.selectedQueryId();
      untracked(() => {
        if (!id) {
          this.cancelLinkedRequests();
          this.linkedSchedules.set([]);
          this.linkedReports.set([]);
          this.linkedLoading.set(false);
          return;
        }
        this.loadLinkedContext(id);
      });
    });
  }

  refresh(): void {
    this.savedQueryService.refresh();
    const id = this.selectedQueryId();
    if (id) this.loadLinkedContext(id);
  }

  selectQuery(query: SavedQuery): void {
    this.selectedId.set(query.savedQueryId);
    this.copiedSql.set(false);
  }

  inspectFromGallery(query: SavedQuery): void {
    this.selectedId.set(query.savedQueryId);
    this.layoutMode.set('workbench');
  }

  toggleQuickScope(scope: SavedQueryFacet): void {
    const s = this.savedQueryService;
    if (scope === 'all') {
      s.ownership.set('all');
      s.scheduled.set('all');
      if (s.runStatus() === 'ATTENTION') s.runStatus.set('all');
    } else if (scope === 'mine') {
      const next = s.ownership() === 'mine' ? 'all' : 'mine';
      s.ownership.set(next);
      if (next === 'mine') s.creator.set('all');
    } else if (scope === 'scheduled') {
      s.scheduled.set(s.scheduled() === 'yes' ? 'all' : 'yes');
    } else if (scope === 'attention') {
      s.runStatus.set(s.runStatus() === 'ATTENTION' ? 'all' : 'ATTENTION');
    }
    s.applyFilterChange();
  }

  onSortChange(sort: SavedQuerySort): void {
    this.savedQueryService.sort.set(sort);
    this.savedQueryService.applyFilterChange();
  }

  clearSearch(): void {
    this.savedQueryService.filter.set('');
    this.savedQueryService.applyFilterChange();
    this.searchInputRef()?.nativeElement.focus();
  }

  onSearchKeydown(event: KeyboardEvent): void {
    if (event.isComposing || event.key !== 'Escape') return;
    if (this.savedQueryService.filter()) {
      event.preventDefault();
      this.savedQueryService.filter.set('');
      this.savedQueryService.applyFilterChange();
    } else {
      (event.currentTarget as HTMLInputElement | null)?.blur();
    }
  }

  setOwnership(val: 'all' | 'mine'): void {
    this.savedQueryService.ownership.set(val);
    if (val === 'mine') this.savedQueryService.creator.set('all');
    this.savedQueryService.applyFilterChange();
  }

  onCreatorChange(val: string): void {
    this.savedQueryService.creator.set(val);
    if (val !== 'all') this.savedQueryService.ownership.set('all');
    this.savedQueryService.applyFilterChange();
  }

  setFormat(val: 'all' | ReportFormat, closePopover = false): void {
    this.savedQueryService.format.set(val);
    this.savedQueryService.applyFilterChange();
    if (closePopover) {
      this.closePop('format', this.formatPopRef()?.nativeElement, this.formatTriggerRef()?.nativeElement);
    }
  }

  setScheduled(val: 'all' | 'yes' | 'no'): void {
    this.savedQueryService.scheduled.set(val);
    this.savedQueryService.applyFilterChange();
  }

  setRunStatus(val: string): void {
    this.savedQueryService.runStatus.set(val);
    this.savedQueryService.applyFilterChange();
  }

  setRedacted(val: 'all' | 'visible' | 'redacted'): void {
    this.savedQueryService.redacted.set(val);
    this.savedQueryService.applyFilterChange();
  }

  setDatePreset(field: 'created' | 'updated' | 'lastRun', preset: TimePreset): void {
    const s = this.savedQueryService;
    if (field === 'created') {
      s.createdPreset.set(preset);
      s.createdFrom.set('');
      s.createdTo.set('');
    } else if (field === 'updated') {
      s.updatedPreset.set(preset);
      s.updatedFrom.set('');
      s.updatedTo.set('');
    } else {
      s.lastRunPreset.set(preset);
      s.lastRunFrom.set('');
      s.lastRunTo.set('');
    }
    s.applyFilterChange();
  }

  onDateFieldChange(field: 'created' | 'updated' | 'lastRun', bound: 'from' | 'to', value: string): void {
    const s = this.savedQueryService;
    if (field === 'created') {
      if (bound === 'from') s.createdFrom.set(value);
      else s.createdTo.set(value);
      s.createdPreset.set('all');
      if (!this.createdRangeInvalid()) s.applyFilterChange();
    } else if (field === 'updated') {
      if (bound === 'from') s.updatedFrom.set(value);
      else s.updatedTo.set(value);
      s.updatedPreset.set('all');
      if (!this.updatedRangeInvalid()) s.applyFilterChange();
    } else {
      if (bound === 'from') s.lastRunFrom.set(value);
      else s.lastRunTo.set(value);
      s.lastRunPreset.set('all');
      if (!this.lastRunRangeInvalid()) s.applyFilterChange();
    }
  }

  clearCreatedRange(): void {
    const s = this.savedQueryService;
    s.createdPreset.set('all');
    s.createdFrom.set('');
    s.createdTo.set('');
    s.applyFilterChange();
  }

  swapDateRange(field: 'created' | 'updated' | 'lastRun'): void {
    const s = this.savedQueryService;
    if (field === 'created') {
      const from = s.createdFrom();
      s.createdFrom.set(s.createdTo());
      s.createdTo.set(from);
      s.createdPreset.set('all');
    } else if (field === 'updated') {
      const from = s.updatedFrom();
      s.updatedFrom.set(s.updatedTo());
      s.updatedTo.set(from);
      s.updatedPreset.set('all');
    } else {
      const from = s.lastRunFrom();
      s.lastRunFrom.set(s.lastRunTo());
      s.lastRunTo.set(from);
      s.lastRunPreset.set('all');
    }
    s.applyFilterChange();
  }

  editChip(target: string): void {
    if (target === 'search') {
      this.searchInputRef()?.nativeElement.focus();
      return;
    }
    if (target === 'pop:created') {
      const trig = this.createdTriggerRef()?.nativeElement;
      if (trig && typeof getComputedStyle === 'function' && getComputedStyle(trig).display !== 'none') {
        openPopoverElement(this.createdPopRef()?.nativeElement, trig);
        this.createdPopOpen.set(true);
      } else {
        this.openFilterDrawer('sq-acc-created');
      }
      return;
    }
    if (target === 'pop:format') {
      const trig = this.formatTriggerRef()?.nativeElement;
      if (trig && typeof getComputedStyle === 'function' && getComputedStyle(trig).display !== 'none') {
        openPopoverElement(this.formatPopRef()?.nativeElement, trig);
        this.formatPopOpen.set(true);
      } else {
        this.openFilterDrawer('sq-sec-format');
      }
      return;
    }
    if (target.startsWith('drawer:')) {
      this.openFilterDrawer(target.slice(7));
    }
  }

  clearChip(key: string): void {
    const s = this.savedQueryService;
    switch (key) {
      case 'q':
        s.filter.set('');
        break;
      case 'ownership':
        s.ownership.set('all');
        break;
      case 'creator':
        s.creator.set('all');
        break;
      case 'created':
        s.createdPreset.set('all');
        s.createdFrom.set('');
        s.createdTo.set('');
        break;
      case 'format':
        s.format.set('all');
        break;
      case 'scheduled':
        s.scheduled.set('all');
        break;
      case 'runStatus':
        s.runStatus.set('all');
        break;
      case 'redacted':
        s.redacted.set('all');
        break;
      case 'updated':
        s.updatedPreset.set('all');
        s.updatedFrom.set('');
        s.updatedTo.set('');
        break;
      case 'lastRun':
        s.lastRunPreset.set('all');
        s.lastRunFrom.set('');
        s.lastRunTo.set('');
        break;
    }
    s.applyFilterChange();
  }

  clearPinned(): void {
    this.savedQueryService.pinnedId.set(null);
    this.savedQueryService.notFoundId.set(null);
    this.savedQueryService.page.set(0);
    this.savedQueryService.refresh();
  }

  onPage(event: PaginatorState): void {
    const nextPage = event.page ?? 0;
    const nextSize = event.rows ?? this.savedQueryService.size();
    if (nextPage === this.savedQueryService.page() && nextSize === this.savedQueryService.size()) return;
    this.savedQueryService.page.set(nextPage);
    this.savedQueryService.size.set(nextSize);
    this.savedQueryService.refresh();
  }

  handlePopToggle(pop: HTMLElement, trigger: HTMLElement, which: 'created' | 'format'): void {
    handleFallbackPopoverToggle(pop, trigger);
    if (!supportsNativePopover()) {
      const open = pop.classList.contains(':popover-open');
      this.createdPopOpen.set(which === 'created' ? open : false);
      this.formatPopOpen.set(which === 'format' ? open : false);
    }
  }

  onPopBeforeToggle(event: Event, pop: HTMLElement, triggerId: string): void {
    const toggleEvent = event as Event & { newState?: string };
    if (toggleEvent.newState === 'open' && typeof document !== 'undefined') {
      positionPopoverToTrigger(pop, document.getElementById(triggerId));
    }
  }

  onPopToggle(event: Event, which: 'created' | 'format'): void {
    const toggleEvent = event as Event & { newState?: string };
    const isOpen = toggleEvent.newState === 'open';
    if (which === 'created') this.createdPopOpen.set(isOpen);
    else this.formatPopOpen.set(isOpen);
  }

  closePop(which: 'created' | 'format', pop: HTMLElement | undefined, returnFocusTo?: HTMLElement | null): void {
    closePopoverElement(pop, returnFocusTo);
    if (which === 'created') this.createdPopOpen.set(false);
    else this.formatPopOpen.set(false);
  }

  openFilterDrawer(focusSectionId?: string): void {
    const dlg = this.filterDrawerRef()?.nativeElement;
    if (!dlg) return;
    if (!dlg.open) {
      if (typeof dlg.showModal === 'function') {
        dlg.showModal();
      } else {
        dlg.setAttribute('open', '');
      }
    }
    this.filterDrawerOpen.set(true);

    if (focusSectionId) {
      const sec = dlg.querySelector<HTMLElement>(`#${focusSectionId}`);
      if (sec) {
        if (sec.tagName === 'DETAILS') {
          (sec as HTMLDetailsElement).open = true;
        }
        sec.scrollIntoView?.({ behavior: 'smooth', block: 'center' });
        this.flashedSectionId.set(focusSectionId);
        if (this.flashTimer) clearTimeout(this.flashTimer);
        this.flashTimer = setTimeout(() => this.flashedSectionId.set(null), 900);
      }
    }
  }

  closeFilterDrawer(): void {
    const dlg = this.filterDrawerRef()?.nativeElement;
    if (dlg?.open) dlg.close();
    this.filterDrawerOpen.set(false);
  }

  onFilterDrawerClose(): void {
    this.filterDrawerOpen.set(false);
  }

  async copySql(query: SavedQuery): Promise<void> {
    if (!query.sql || typeof navigator === 'undefined') return;
    try {
      await navigator.clipboard.writeText(query.sql);
      this.copiedSql.set(true);
      if (this.copyTimer) clearTimeout(this.copyTimer);
      this.copyTimer = setTimeout(() => this.copiedSql.set(false), 1800);
    } catch (err) {
      console.error('Failed to copy SQL:', err);
    }
  }

  // ---------- Actions ----------

  openRun(query: SavedQuery): void {
    if (!query.sql || !this.savedQueryService.canRun()) return;
    this.runTarget = query;
    this.runFormat = this.preferredFormat(query.format);
    this.runDialogVisible.set(true);
  }

  confirmRun(): void {
    const target = this.runTarget;
    if (!target) return;
    this.runDialogVisible.set(false);
    this.savedQueryService.run(target, this.runFormat);
  }

  openSchedule(query: SavedQuery): void {
    this.scheduleTarget = query;
    this.scheduleDialogVisible.set(true);
  }

  onScheduleDialogVisibleChange(visible: boolean): void {
    this.scheduleDialogVisible.set(visible);
    if (!visible) {
      const id = this.selectedQuery()?.savedQueryId;
      if (id) this.loadLinkedContext(id);
    }
  }

  openSchedules(query: SavedQuery): void {
    this.schedules.page.set(0);
    this.schedules.savedQueryId.set(query.savedQueryId);
    this.schedules.filter.set('');
    this.layout.showSchedules();
    this.schedules.refresh();
  }

  openReportsForQuery(query: SavedQuery): void {
    this.savedQueryService.closeDrawer();
    this.reportService.openForSavedQuery(query.savedQueryId);
    this.layout.showReports();
  }

  inspectReport(reportId: string): void {
    this.savedQueryService.closeDrawer();
    this.reportService.openInspector(reportId);
    this.layout.showReports();
  }

  downloadReport(report: ReportStatusResponse): void {
    this.reportService.download(report);
  }

  openEdit(query: SavedQuery): void {
    this.editTarget = query;
    this.editName = query.name;
    this.editFormat = this.preferredFormat(query.format);
    this.editSql.set(query.sql ?? '');
    this.editViolations.set([]);
    this.editDialogVisible.set(true);
  }

  saveEdit(): void {
    const target = this.editTarget;
    const name = this.editName.trim();
    if (!target || !name || this.isSaving()) return;

    this.isSaving.set(true);
    this.savedQueryService
      .edit(target.savedQueryId, {
        name,
        format: this.editFormat,
        sql: this.editSql()
      })
      .subscribe({
        next: updated => {
          this.isSaving.set(false);
          this.editDialogVisible.set(false);
          this.selectedId.set(updated.savedQueryId);
        },
        error: (error: unknown) => {
          this.isSaving.set(false);
          const violations = invalidSqlViolations(error);
          this.editViolations.set(
            violations.length
              ? violations
              : [{ code: 'ERROR', message: requestErrorDetail(error) }]
          );
        }
      });
  }

  confirmDelete(query: SavedQuery): void {
    this.confirmation.confirm({
      header: 'Delete saved query',
      message: `Delete “${query.name}”? Its ${query.scheduleCount} schedule(s) will also be removed; existing report files remain until TTL.`,
      icon: 'pi pi-exclamation-triangle',
      acceptLabel: 'Delete',
      rejectLabel: 'Cancel',
      acceptButtonStyleClass: 'p-button-danger',
      rejectButtonStyleClass: 'p-button-text',
      accept: () => {
        this.savedQueryService.remove(query.savedQueryId).subscribe({
          next: () => {
            if (this.selectedId() === query.savedQueryId) {
              this.selectedId.set(null);
            }
          },
          error: () => undefined
        });
      }
    });
  }

  // ---------- Helpers ----------

  statusDotClass(query: SavedQuery): 'err' | 'ok' | 'info' | '' {
    if (needsAttention(query) || query.lastRunStatus === 'FAILED') return 'err';
    if (query.lastRunStatus === 'READY') return 'ok';
    if (query.lastRunStatus === 'GENERATING' || query.lastRunStatus === 'QUEUED') return 'info';
    return '';
  }

  sqlTeaser(query: SavedQuery): string {
    if (query.sqlRedacted || !query.sql) return 'SQL redacted by column policy';
    return query.sql.replace(/\s+/g, ' ').trim();
  }

  teaserTokens(query: SavedQuery): SqlToken[] {
    return query.sql ? highlightSql(query.sql) : [];
  }

  isReportReadyAndFresh(report: ReportStatusResponse): boolean {
    if (report.status !== 'READY') return false;
    if (!report.expiresAt) return true;
    return new Date(report.expiresAt).getTime() > Date.now();
  }

  isActiveReportItem(report: ReportStatusResponse): boolean {
    return isActiveReport(report);
  }

  formatDate(iso: string | null | undefined): string {
    return this.layout.formatDateTime(iso, {
      day: '2-digit',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23'
    });
  }

  timeAgo(iso: string | null | undefined): string {
    if (!iso) return this.t('common.never', {}, 'never');
    const then = new Date(iso).getTime();
    if (Number.isNaN(then)) return '';
    const minutes = Math.floor(Math.max(0, Date.now() - then) / 60_000);
    if (minutes < 1) return this.t('common.justNow', {}, 'just now');
    if (minutes < 60) return this.t('common.minutesAgo', { count: minutes }, `${minutes}m ago`);
    const hours = Math.floor(minutes / 60);
    if (hours < 24) return this.t('common.hoursAgo', { count: hours }, `${hours}h ago`);
    const days = Math.floor(hours / 24);
    if (days < 30) return this.t('common.daysAgo', { count: days }, `${days}d ago`);
    const months = Math.floor(days / 30);
    return months < 12
      ? this.t('saved.monthsAgo', { count: months }, `${months}mo ago`)
      : this.t('saved.yearsAgo', { count: Math.floor(months / 12) }, `${Math.floor(months / 12)}y ago`);
  }

  private preferredFormat(format: ReportFormat): ReportFormat {
    const options = this.formatOptions();
    if (options.some(option => option.value === format)) return format;
    return options[0]?.value ?? 'csv';
  }

  private cancelLinkedRequests(): void {
    this.linkedSchedulesSub?.unsubscribe();
    this.linkedSchedulesSub = null;
    this.linkedReportsSub?.unsubscribe();
    this.linkedReportsSub = null;
  }

  private loadLinkedContext(savedQueryId: string): void {
    this.cancelLinkedRequests();
    const seq = ++this.linkedSeq;
    const loadSchedules = this.savedQueryService.scheduling();
    const loadReports = this.reportService.visible();
    let pending = (loadSchedules ? 1 : 0) + (loadReports ? 1 : 0);
    const markDone = () => {
      pending = Math.max(0, pending - 1);
      if (seq === this.linkedSeq && pending === 0) {
        this.linkedLoading.set(false);
      }
    };

    if (!loadSchedules) this.linkedSchedules.set([]);
    if (!loadReports) this.linkedReports.set([]);
    if (pending === 0) {
      this.linkedLoading.set(false);
      return;
    }

    this.linkedLoading.set(true);

    if (loadSchedules) {
      this.linkedSchedulesSub = this.schedules.listForSavedQuery(savedQueryId, 5).subscribe({
        next: res => {
          if (seq === this.linkedSeq) this.linkedSchedules.set(res.items ?? []);
          markDone();
        },
        error: () => {
          if (seq === this.linkedSeq) this.linkedSchedules.set([]);
          markDone();
        }
      });
    }

    if (loadReports) {
      this.linkedReportsSub = this.reportService.listForSavedQuery(savedQueryId, 4).subscribe({
        next: res => {
          if (seq === this.linkedSeq) this.linkedReports.set(res.items ?? []);
          markDone();
        },
        error: () => {
          if (seq === this.linkedSeq) this.linkedReports.set([]);
          markDone();
        }
      });
    }
  }
}
