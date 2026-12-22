import { Component, DestroyRef, ElementRef, computed, effect, inject, signal, viewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { ConfirmationService } from 'primeng/api';
import { ButtonModule } from 'primeng/button';
import { MessageModule } from 'primeng/message';
import { PaginatorModule, PaginatorState } from 'primeng/paginator';
import { TooltipModule } from 'primeng/tooltip';
import { ReportService } from '../../core/services/report.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { LayoutService } from '../../core/services/layout.service';
import {
  ReportFormat,
  ReportKpiFilter,
  ReportSort,
  ReportStatusResponse,
  isActiveReport
} from '../../core/models/report.models';
import { TimePreset } from '../../core/models/saved-query.models';
import { IconComponent } from '../../components/icon/icon.component';
import { formatShortLocalDateTime, isDateRangeInvalid } from '../../shared/utils/date-range';
import {
  closePopoverElement,
  handleFallbackPopoverToggle,
  installDialogLightDismissFallback,
  openPopoverElement,
  positionPopoverToTrigger,
  supportsNativePopover
} from '../../shared/utils/popover-dialog';

interface KpiCardView {
  key: ReportKpiFilter;
  pressed: boolean;
  label: string;
  val: number;
  sub: string;
  cls: 'acc' | 'ok' | 'warn' | 'err';
}

interface ReportFeedGroup {
  label: string;
  items: ReportStatusResponse[];
}

interface ActiveReportChip {
  key: string;
  k: string;
  v: string;
  cls?: 'err' | 'warn' | '';
  target: string;
}

interface ReportStatusOption {
  value: string;
  label: string;
  dot?: string;
  count?: number;
}

interface NumericRangePreset {
  key: string;
  label: string;
  min: number | null;
  max: number | null;
}

const DAY_MS = 86_400_000;
const HOUR_MS = 3_600_000;

const STATUS_DOTS: Record<string, string> = {
  all: '',
  ACTIVE: 'acc',
  READY: 'ok',
  GENERATING: 'acc',
  QUEUED: 'info',
  FAILED: 'err',
  CANCELLED: 'warn',
  EXPIRED: ''
};

@Component({
  selector: 'nabeh-reports-page',
  standalone: true,
  imports: [CommonModule, FormsModule, ButtonModule, MessageModule, PaginatorModule, TooltipModule, TranslocoPipe, IconComponent],
  templateUrl: './reports-page.component.html',
  styleUrls: ['./reports-page.component.scss']
})
export class ReportsPageComponent {
  readonly reportService = inject(ReportService);
  private readonly savedQueryService = inject(SavedQueryService);
  private readonly layout = inject(LayoutService);
  private readonly confirmation = inject(ConfirmationService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly transloco = inject(TranslocoService, { optional: true });

  readonly searchInputRef = viewChild<ElementRef<HTMLInputElement>>('searchInput');
  readonly createdPopRef = viewChild<ElementRef<HTMLElement>>('createdPop');
  readonly createdTriggerRef = viewChild<ElementRef<HTMLButtonElement>>('createdTrigger');
  readonly statusPopRef = viewChild<ElementRef<HTMLElement>>('statusPop');
  readonly statusTriggerRef = viewChild<ElementRef<HTMLButtonElement>>('statusTrigger');
  readonly originPopRef = viewChild<ElementRef<HTMLElement>>('originPop');
  readonly originTriggerRef = viewChild<ElementRef<HTMLButtonElement>>('originTrigger');
  readonly filterDrawerRef = viewChild<ElementRef<HTMLDialogElement>>('filterDrawer');
  readonly inspectorDialogRef = viewChild<ElementRef<HTMLDialogElement>>('inspectorDialog');

  readonly createdPopOpen = signal(false);
  readonly statusPopOpen = signal(false);
  readonly originPopOpen = signal(false);
  readonly filterDrawerOpen = signal(false);
  readonly flashedSectionId = signal<string | null>(null);

  readonly inspectorReport = signal<ReportStatusResponse | null>(null);
  get spotlightStages(): string[] {
    this.layout.locale();
    return [
      this.t('reports.stageQueued', {}, 'Queued'),
      this.t('reports.stagePlanning', {}, 'Planning'),
      this.t('reports.stageStreaming', {}, 'Streaming rows'),
      this.t('reports.stageReady', {}, 'Ready')
    ];
  }

  get inspectorSteps(): string[] {
    this.layout.locale();
    return [
      this.t('reports.stepAdmitted', {}, 'Admitted & Queued'),
      this.t('reports.stepReplan', {}, 'Re-plan & Guard Check'),
      this.t('reports.stepStreaming', {}, 'Streaming Cursor')
    ];
  }

  get timePresetOptions(): readonly { value: TimePreset; label: string }[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('saved.presetAll', {}, 'Any time') },
      { value: '24h', label: this.t('saved.preset24h', {}, 'Last 24h') },
      { value: '7d', label: this.t('saved.preset7d', {}, 'Last 7 days') },
      { value: '30d', label: this.t('saved.preset30d', {}, 'Last 30 days') }
    ];
  }

  get originOptions(): readonly { value: string; label: string }[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('reports.allOrigins', {}, 'All origins') },
      { value: 'QUESTION', label: this.t('reports.originQuestion', {}, 'Chat question') },
      { value: 'SAVED', label: this.t('reports.originSaved', {}, 'Saved query') },
      { value: 'SCHEDULE', label: this.t('reports.originSchedule', {}, 'Scheduled') }
    ];
  }

  get formatOptions(): readonly { value: 'all' | ReportFormat; label: string }[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('reports.all', {}, 'All') },
      { value: 'csv', label: 'CSV' },
      { value: 'xlsx', label: 'XLSX' }
    ];
  }

  get expiryOptions(): readonly { value: 'all' | 'active' | 'soon' | 'expired'; label: string }[] {
    this.layout.locale();
    return [
      { value: 'all', label: this.t('reports.expiryAll', {}, 'Any TTL') },
      { value: 'active', label: this.t('reports.expiryActive', {}, 'Not expired') },
      { value: 'soon', label: this.t('reports.expirySoon', {}, 'Expiring ≤ 24h') },
      { value: 'expired', label: this.t('reports.expiryExpired', {}, 'Expired') }
    ];
  }

  get rowPresets(): readonly NumericRangePreset[] {
    this.layout.locale();
    return [
      { key: 'any', label: this.t('reports.anyRows', {}, 'Any rows'), min: null, max: null },
      { key: 'sm', label: '< 10K', min: null, max: 10_000 },
      { key: 'md', label: '10K–100K', min: 10_000, max: 100_000 },
      { key: 'lg', label: '100K+', min: 100_000, max: null }
    ];
  }

  get sizePresets(): readonly NumericRangePreset[] {
    this.layout.locale();
    return [
      { key: 'any', label: this.t('reports.anySize', {}, 'Any size'), min: null, max: null },
      { key: 'sm', label: '< 1 MiB', min: null, max: 1 },
      { key: 'md', label: '1–10 MiB', min: 1, max: 10 },
      { key: 'lg', label: '10+ MiB', min: 10, max: null }
    ];
  }

  readonly statusOptions = computed<ReportStatusOption[]>(() => {
    this.layout.locale();
    const s = this.reportService.summary();
    return [
      { value: 'all', label: this.t('reports.allStatuses', {}, 'All statuses'), count: s?.totalCount },
      { value: 'ACTIVE', label: this.t('reports.statusActiveLive', {}, 'Active (live)'), dot: 'acc', count: s?.activeCount },
      { value: 'READY', label: this.t('reports.statusReady', {}, 'Ready'), dot: 'ok', count: s?.readyCount },
      { value: 'GENERATING', label: this.t('reports.statusGenerating', {}, 'Generating'), dot: 'acc' },
      { value: 'QUEUED', label: this.t('reports.statusQueued', {}, 'Queued'), dot: 'info' },
      { value: 'FAILED', label: this.t('reports.statusFailed', {}, 'Failed'), dot: 'err', count: s?.failedCount },
      { value: 'CANCELLED', label: this.t('reports.statusCancelled', {}, 'Cancelled'), dot: 'warn' },
      { value: 'EXPIRED', label: this.t('reports.statusExpired', {}, 'Expired'), dot: '' }
    ];
  });

  readonly kpiCards = computed<KpiCardView[]>(() => {
    this.layout.locale();
    const s = this.reportService.summary();
    const list = this.reportService.reports();
    const activeCount = s?.activeCount ?? list.filter(isActiveReport).length;
    const readyItems = list.filter(r => r.status === 'READY' && !this.isExpired(r));
    const readyCount = s?.readyCount ?? readyItems.length;
    const readyBytes = s?.readyBytes ?? readyItems.reduce((acc, r) => acc + r.byteSize, 0);
    const soonCount = s?.expiringSoonCount ?? list.filter(r => this.isExpiringSoon(r)).length;
    const failedCount = s?.failedCount ?? list.filter(r => r.status === 'FAILED').length;

    const curStatus = this.reportService.status();
    const curExpiry = this.reportService.expiry();

    return [
      {
        key: 'ACTIVE',
        pressed: curStatus === 'ACTIVE',
        label: this.t('reports.kpiActiveLabel', {}, 'Running & Queued'),
        val: activeCount,
        sub: activeCount > 0 ? this.t('reports.kpiActiveSubActive', {}, 'Auto-polling every 2s') : this.t('reports.kpiActiveSubIdle', {}, 'Queue idle'),
        cls: 'acc'
      },
      {
        key: 'READY',
        pressed: curStatus === 'READY',
        label: this.t('reports.kpiReadyLabel', {}, 'Ready to Download'),
        val: readyCount,
        sub: readyCount > 0 ? this.t('reports.kpiReadySubReady', { size: this.formatBytes(readyBytes) }, `${this.formatBytes(readyBytes)} total`) : this.t('reports.kpiReadySubEmpty', {}, 'No ready files'),
        cls: 'ok'
      },
      {
        key: 'SOON',
        pressed: curExpiry === 'soon',
        label: this.t('reports.kpiSoonLabel', {}, 'Expiring ≤ 24h'),
        val: soonCount,
        sub: soonCount > 0 ? this.t('reports.kpiSoonSubWarn', {}, 'Download before TTL') : this.t('reports.kpiSoonSubOk', {}, 'All healthy'),
        cls: 'warn'
      },
      {
        key: 'FAILED',
        pressed: curStatus === 'FAILED',
        label: this.t('reports.kpiFailedLabel', {}, 'Failed'),
        val: failedCount,
        sub: failedCount > 0 ? this.t('reports.kpiFailedSubWarn', {}, 'Needs review') : this.t('reports.kpiFailedSubOk', {}, 'Zero failures'),
        cls: 'err'
      }
    ];
  });

  t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const value = this.transloco.translate(key, params);
    return value && value !== key ? value : fallback;
  }

  readonly activeJobs = computed<ReportStatusResponse[]>(() =>
    this.reportService.reports().filter(isActiveReport)
  );

  readonly feedGroups = computed<ReportFeedGroup[]>(() => {
    const items = this.reportService.reports();
    if (items.length === 0) return [];
    const sort = this.reportService.sort();
    if (sort !== 'createdAt:desc' && sort !== 'createdAt:asc') {
      const label =
        sort === 'byteSize:desc'
          ? this.t('reports.largestFiles', {}, 'Largest files')
          : sort === 'rowCount:desc'
            ? this.t('reports.mostRows', {}, 'Most rows')
            : this.t('reports.expiringSoonest', {}, 'Expiring soonest');
      return [{ label, items }];
    }
    const groups: ReportFeedGroup[] = [];
    const byBucket = new Map<string, ReportFeedGroup>();
    for (const report of items) {
      const bucket = this.dateBucket(report.createdAt);
      let group = byBucket.get(bucket);
      if (!group) {
        group = { label: bucket, items: [] };
        byBucket.set(bucket, group);
        groups.push(group);
      }
      group.items.push(report);
    }
    return groups;
  });

  readonly createdButtonLabel = computed(() => {
    this.layout.locale();
    const preset = this.reportService.createdPreset();
    if (preset !== 'all') return this.t('reports.lastPreset', { preset }, `Last ${preset}`);
    if (this.reportService.createdFrom() || this.reportService.createdTo()) {
      return this.t('reports.customDate', {}, 'Custom date');
    }
    return this.t('reports.chipCreated', {}, 'Created');
  });

  readonly statusButtonMeta = computed(() => ({ dot: STATUS_DOTS[this.reportService.status()] ?? '' }));
  readonly statusButtonLabel = computed(() => {
    this.layout.locale();
    const st = this.reportService.status();
    return st !== 'all'
      ? this.t('reports.statusWithShort', { value: this.statusShortLabel(st) }, `Status: ${this.statusShortLabel(st)}`)
      : this.t('reports.chipStatus', {}, 'Status');
  });
  readonly originButtonLabel = computed(() => {
    this.layout.locale();
    const origin = this.reportService.origin();
    return origin !== 'all'
      ? this.t('reports.originWithValue', { value: this.originLabel(origin) }, `Origin: ${this.originLabel(origin)}`)
      : this.t('reports.chipOrigin', {}, 'Origin');
  });

  private statusShortLabel(status: string): string {
    switch (status) {
      case 'ACTIVE': return this.t('reports.statusActive', {}, 'Active');
      case 'READY': return this.t('reports.statusReady', {}, 'Ready');
      case 'GENERATING': return this.t('reports.statusGenerating', {}, 'Generating');
      case 'QUEUED': return this.t('reports.statusQueued', {}, 'Queued');
      case 'FAILED': return this.t('reports.statusFailed', {}, 'Failed');
      case 'CANCELLED': return this.t('reports.statusCancelled', {}, 'Cancelled');
      case 'EXPIRED': return this.t('reports.statusExpired', {}, 'Expired');
      default: return status;
    }
  }

  private originLabel(origin: string): string {
    switch (origin) {
      case 'QUESTION': return this.t('reports.chat', {}, 'Chat');
      case 'SAVED': return this.t('reports.savedQuery', {}, 'Saved query');
      case 'SCHEDULE': return this.t('reports.scheduled', {}, 'Scheduled');
      default: return origin;
    }
  }

  readonly currentRowPreset = computed(
    () =>
      this.rowPresets.find(
        p => p.min === this.reportService.minRows() && p.max === this.reportService.maxRows()
      )?.key ?? ''
  );

  readonly currentSizePreset = computed(
    () =>
      this.sizePresets.find(
        p => p.min === this.reportService.minMb() && p.max === this.reportService.maxMb()
      )?.key ?? ''
  );

  readonly createdRangeInvalid = computed(() =>
    isDateRangeInvalid(this.reportService.createdFrom(), this.reportService.createdTo())
  );

  readonly rowsRangeInvalid = computed(() => {
    const min = this.reportService.minRows();
    const max = this.reportService.maxRows();
    return min !== null && max !== null && min > max;
  });

  readonly sizeRangeInvalid = computed(() => {
    const min = this.reportService.minMb();
    const max = this.reportService.maxMb();
    return min !== null && max !== null && min > max;
  });

  readonly hasAnyFilterOrSearch = computed(
    () => this.reportService.activeFilterCount() > 0 || Boolean(this.reportService.filter().trim())
  );

  readonly activeChips = computed<ActiveReportChip[]>(() => {
    this.layout.locale();
    const r = this.reportService;
    const chips: ActiveReportChip[] = [];
    if (r.filter().trim()) {
      chips.push({ key: 'q', k: this.t('reports.chipSearch', {}, 'Search'), v: `“${r.filter().trim()}”`, target: 'search' });
    }
    if (r.createdActive()) {
      chips.push({
        key: 'created',
        k: this.t('reports.chipCreated', {}, 'Created'),
        v:
          r.createdPreset() !== 'all'
            ? this.t('reports.lastPreset', { preset: r.createdPreset() }, `Last ${r.createdPreset()}`)
            : `${formatShortLocalDateTime(r.createdFrom(), this.layout.formatLocale())} → ${formatShortLocalDateTime(r.createdTo(), this.layout.formatLocale())}`,
        target: 'pop:created'
      });
    }
    if (r.status() !== 'all') {
      const st = r.status();
      chips.push({
        key: 'status',
        k: this.t('reports.chipStatus', {}, 'Status'),
        v: this.statusShortLabel(st),
        cls: st === 'FAILED' ? 'err' : st === 'CANCELLED' ? 'warn' : '',
        target: 'pop:status'
      });
    }
    if (r.origin() !== 'all') {
      chips.push({
        key: 'origin',
        k: this.t('reports.chipOrigin', {}, 'Origin'),
        v: this.originLabel(r.origin()),
        target: 'pop:origin'
      });
    }
    if (r.format() !== 'all') {
      chips.push({ key: 'format', k: this.t('reports.chipFormat', {}, 'Format'), v: r.format().toUpperCase(), target: 'drawer:rep-sec-format' });
    }
    if (r.expiry() !== 'all') {
      const exp = r.expiry();
      const expLbl = exp === 'active'
        ? this.t('reports.expiryActive', {}, 'Not expired')
        : exp === 'soon'
          ? this.t('reports.expirySoon', {}, 'Expiring ≤ 24h')
          : this.t('reports.expiryExpired', {}, 'Expired');
      chips.push({
        key: 'expiry',
        k: this.t('reports.chipTtl', {}, 'TTL'),
        v: expLbl,
        cls: exp === 'soon' ? 'warn' : '',
        target: 'drawer:rep-sec-expiry'
      });
    }
    if (r.minRows() !== null || r.maxRows() !== null) {
      const minText = r.minRows() !== null ? this.layout.formatNumber(r.minRows()) : '0';
      const maxText = r.maxRows() !== null ? this.layout.formatNumber(r.maxRows()) : '∞';
      chips.push({ key: 'rows', k: this.t('reports.chipRows', {}, 'Rows'), v: `${minText}–${maxText}`, target: 'drawer:rep-sec-rows' });
    }
    if (r.minMb() !== null || r.maxMb() !== null) {
      chips.push({
        key: 'mb',
        k: this.t('reports.chipSize', {}, 'Size'),
        v: `${r.minMb() ?? '0'}–${r.maxMb() ?? '∞'} MiB`,
        target: 'drawer:rep-sec-size'
      });
    }
    return chips;
  });

  readonly matchReadout = computed(() => {
    this.layout.locale();
    const total = this.reportService.total();
    const shown = this.reportService.reports().length;
    if (total === 0) return this.t('reports.matchZero', {}, '0 matches');
    return this.t('reports.matchPartial', { shown, total }, `Showing ${shown} of ${total}`);
  });

  readonly drawerApplyLabel = computed(() => {
    this.layout.locale();
    const total = this.reportService.total();
    return this.t('reports.drawerShow', { total }, `Show ${total} ${total === 1 ? 'report' : 'reports'}`);
  });

  readonly scopedSavedQueryName = computed(() => {
    const id = this.reportService.savedQueryId();
    if (!id) return null;
    return this.savedQueryService.items().find(q => q.savedQueryId === id)?.name ?? id;
  });

  private inspectorFallbackCleanup: (() => void) | null = null;
  private filterDrawerFallbackCleanup: (() => void) | null = null;
  private fetchedInspectorId: string | null = null;
  private numberFilterTimer: ReturnType<typeof setTimeout> | null = null;
  private flashTimer: ReturnType<typeof setTimeout> | null = null;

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
      this.inspectorFallbackCleanup?.();
      this.filterDrawerFallbackCleanup?.();
      if (this.numberFilterTimer) clearTimeout(this.numberFilterTimer);
      if (this.flashTimer) clearTimeout(this.flashTimer);
    });

    effect(() => {
      const fDlg = this.filterDrawerRef()?.nativeElement;
      if (fDlg && !this.filterDrawerFallbackCleanup) {
        this.filterDrawerFallbackCleanup = installDialogLightDismissFallback(fDlg);
      }
    });

    effect(() => {
      const dlg = this.inspectorDialogRef()?.nativeElement;
      if (dlg && !this.inspectorFallbackCleanup) {
        this.inspectorFallbackCleanup = installDialogLightDismissFallback(dlg);
      }

      const targetId = this.reportService.inspectorReportId();
      const list = this.reportService.reports();
      if (!targetId) {
        this.fetchedInspectorId = null;
        this.inspectorReport.set(null);
        if (dlg?.open) dlg.close();
        return;
      }

      const inPage = list.find(item => item.reportId === targetId);
      if (inPage) {
        this.inspectorReport.set(inPage);
        this.ensureDialogOpen(dlg);
      } else if (this.fetchedInspectorId !== targetId) {
        this.fetchedInspectorId = targetId;
        this.reportService.getReport(targetId).subscribe({
          next: fetched => {
            if (this.reportService.inspectorReportId() === targetId) {
              this.inspectorReport.set(fetched);
              this.ensureDialogOpen(dlg);
            }
          },
          error: () => {
            if (this.reportService.inspectorReportId() === targetId) {
              this.reportService.inspectorReportId.set(null);
            }
          }
        });
      }
    });
  }

  refresh(): void {
    this.reportService.refresh();
  }

  toggleKpi(key: ReportKpiFilter): void {
    const r = this.reportService;
    if (key === 'SOON') {
      const next = r.expiry() === 'soon' ? 'all' : 'soon';
      r.expiry.set(next);
      if (next === 'soon' && r.status() === 'EXPIRED') r.status.set('all');
    } else {
      const next = r.status() === key ? 'all' : key;
      r.status.set(next);
      if (next === 'READY' && r.expiry() === 'expired') r.expiry.set('all');
    }
    r.applyFilterChange();
  }

  onSortChange(sort: ReportSort): void {
    this.reportService.sort.set(sort);
    this.reportService.applyFilterChange();
  }

  clearSearch(): void {
    this.reportService.filter.set('');
    this.reportService.applyFilterChange();
    this.searchInputRef()?.nativeElement.focus();
  }

  onSearchKeydown(event: KeyboardEvent): void {
    if (event.isComposing || event.key !== 'Escape') return;
    if (this.reportService.filter()) {
      event.preventDefault();
      this.reportService.filter.set('');
      this.reportService.applyFilterChange();
    } else {
      (event.currentTarget as HTMLInputElement | null)?.blur();
    }
  }

  setStatus(val: string, closePopover = false): void {
    const r = this.reportService;
    r.status.set(val);
    if (val === 'READY' && r.expiry() === 'expired') r.expiry.set('all');
    r.applyFilterChange();
    if (closePopover) {
      this.closePop('status', this.statusPopRef()?.nativeElement, this.statusTriggerRef()?.nativeElement);
    }
  }

  setOrigin(val: string, closePopover = false): void {
    this.reportService.origin.set(val);
    this.reportService.applyFilterChange();
    if (closePopover) {
      this.closePop('origin', this.originPopRef()?.nativeElement, this.originTriggerRef()?.nativeElement);
    }
  }

  setFormat(val: 'all' | ReportFormat): void {
    this.reportService.format.set(val);
    this.reportService.applyFilterChange();
  }

  setExpiry(val: 'all' | 'active' | 'soon' | 'expired'): void {
    const r = this.reportService;
    r.expiry.set(val);
    if (val === 'soon' && r.status() === 'EXPIRED') r.status.set('all');
    r.applyFilterChange();
  }

  setCreatedPreset(preset: TimePreset): void {
    this.reportService.createdPreset.set(preset);
    this.reportService.createdFrom.set('');
    this.reportService.createdTo.set('');
    this.reportService.applyFilterChange();
  }

  onCreatedDateChange(bound: 'from' | 'to', value: string): void {
    if (bound === 'from') this.reportService.createdFrom.set(value);
    else this.reportService.createdTo.set(value);
    this.reportService.createdPreset.set('all');
    if (!this.createdRangeInvalid()) {
      this.reportService.applyFilterChange();
    }
  }

  clearCreatedRange(): void {
    this.reportService.createdPreset.set('all');
    this.reportService.createdFrom.set('');
    this.reportService.createdTo.set('');
    this.reportService.applyFilterChange();
  }

  swapCreatedRange(): void {
    const from = this.reportService.createdFrom();
    this.reportService.createdFrom.set(this.reportService.createdTo());
    this.reportService.createdTo.set(from);
    this.reportService.createdPreset.set('all');
    this.reportService.applyFilterChange();
  }

  applyRowPreset(key: string): void {
    const preset = this.rowPresets.find(p => p.key === key);
    if (!preset) return;
    if (this.numberFilterTimer) {
      clearTimeout(this.numberFilterTimer);
      this.numberFilterTimer = null;
    }
    this.reportService.minRows.set(preset.min);
    this.reportService.maxRows.set(preset.max);
    this.reportService.applyFilterChange();
  }

  applySizePreset(key: string): void {
    const preset = this.sizePresets.find(p => p.key === key);
    if (!preset) return;
    if (this.numberFilterTimer) {
      clearTimeout(this.numberFilterTimer);
      this.numberFilterTimer = null;
    }
    this.reportService.minMb.set(preset.min);
    this.reportService.maxMb.set(preset.max);
    this.reportService.applyFilterChange();
  }

  swapRowsRange(): void {
    if (this.numberFilterTimer) {
      clearTimeout(this.numberFilterTimer);
      this.numberFilterTimer = null;
    }
    const min = this.reportService.minRows();
    this.reportService.minRows.set(this.reportService.maxRows());
    this.reportService.maxRows.set(min);
    this.reportService.applyFilterChange();
  }

  swapSizeRange(): void {
    if (this.numberFilterTimer) {
      clearTimeout(this.numberFilterTimer);
      this.numberFilterTimer = null;
    }
    const min = this.reportService.minMb();
    this.reportService.minMb.set(this.reportService.maxMb());
    this.reportService.maxMb.set(min);
    this.reportService.applyFilterChange();
  }

  clearSavedQueryScope(): void {
    this.reportService.savedQueryId.set(null);
    this.reportService.page.set(0);
    this.reportService.refresh();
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
        this.openFilterDrawer('rep-sec-created');
      }
      return;
    }
    if (target === 'pop:status') {
      const trig = this.statusTriggerRef()?.nativeElement;
      if (trig && typeof getComputedStyle === 'function' && getComputedStyle(trig).display !== 'none') {
        openPopoverElement(this.statusPopRef()?.nativeElement, trig);
        this.statusPopOpen.set(true);
      } else {
        this.openFilterDrawer('rep-sec-status');
      }
      return;
    }
    if (target === 'pop:origin') {
      const trig = this.originTriggerRef()?.nativeElement;
      if (trig && typeof getComputedStyle === 'function' && getComputedStyle(trig).display !== 'none') {
        openPopoverElement(this.originPopRef()?.nativeElement, trig);
        this.originPopOpen.set(true);
      } else {
        this.openFilterDrawer('rep-sec-origin');
      }
      return;
    }
    if (target.startsWith('drawer:')) {
      this.openFilterDrawer(target.slice(7));
    }
  }

  clearChip(key: string): void {
    const r = this.reportService;
    switch (key) {
      case 'q':
        r.filter.set('');
        break;
      case 'created':
        r.createdPreset.set('all');
        r.createdFrom.set('');
        r.createdTo.set('');
        break;
      case 'status':
        r.status.set('all');
        break;
      case 'origin':
        r.origin.set('all');
        break;
      case 'format':
        r.format.set('all');
        break;
      case 'expiry':
        r.expiry.set('all');
        break;
      case 'rows':
        if (this.numberFilterTimer) {
          clearTimeout(this.numberFilterTimer);
          this.numberFilterTimer = null;
        }
        r.minRows.set(null);
        r.maxRows.set(null);
        break;
      case 'mb':
        if (this.numberFilterTimer) {
          clearTimeout(this.numberFilterTimer);
          this.numberFilterTimer = null;
        }
        r.minMb.set(null);
        r.maxMb.set(null);
        break;
    }
    r.applyFilterChange();
  }

  onPage(event: PaginatorState): void {
    const nextPage = event.page ?? 0;
    const nextSize = event.rows ?? this.reportService.size();
    if (nextPage === this.reportService.page() && nextSize === this.reportService.size()) return;
    this.reportService.highlightedId.set(null);
    this.reportService.page.set(nextPage);
    this.reportService.size.set(nextSize);
    this.reportService.refresh();
  }

  handlePopToggle(pop: HTMLElement, trigger: HTMLElement, which: 'created' | 'status' | 'origin'): void {
    handleFallbackPopoverToggle(pop, trigger);
    if (!supportsNativePopover()) {
      const open = pop.classList.contains(':popover-open');
      this.createdPopOpen.set(which === 'created' ? open : false);
      this.statusPopOpen.set(which === 'status' ? open : false);
      this.originPopOpen.set(which === 'origin' ? open : false);
    }
  }

  onPopBeforeToggle(event: Event, pop: HTMLElement, triggerId: string): void {
    const toggleEvent = event as Event & { newState?: string };
    if (toggleEvent.newState === 'open' && typeof document !== 'undefined') {
      positionPopoverToTrigger(pop, document.getElementById(triggerId));
    }
  }

  onPopToggle(event: Event, which: 'created' | 'status' | 'origin'): void {
    const toggleEvent = event as Event & { newState?: string };
    const isOpen = toggleEvent.newState === 'open';
    if (which === 'created') this.createdPopOpen.set(isOpen);
    else if (which === 'status') this.statusPopOpen.set(isOpen);
    else this.originPopOpen.set(isOpen);
  }

  closePop(
    which: 'created' | 'status' | 'origin',
    pop: HTMLElement | undefined,
    returnFocusTo?: HTMLElement | null
  ): void {
    closePopoverElement(pop, returnFocusTo);
    if (which === 'created') this.createdPopOpen.set(false);
    else if (which === 'status') this.statusPopOpen.set(false);
    else this.originPopOpen.set(false);
  }

  openFilterDrawer(focusSectionId?: string): void {
    const dlg = this.filterDrawerRef()?.nativeElement;
    if (!dlg) return;
    this.ensureDialogOpen(dlg);
    this.filterDrawerOpen.set(true);

    if (focusSectionId) {
      const sec = dlg.querySelector<HTMLElement>(`#${focusSectionId}`);
      if (sec) {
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

  onNumberFilterChange(field: 'minRows' | 'maxRows' | 'minMb' | 'maxMb', raw: unknown): void {
    let next: number | null = null;
    if (raw !== '' && raw !== null && raw !== undefined) {
      const parsed = Number(raw);
      if (Number.isFinite(parsed) && parsed >= 0) {
        next = parsed;
      }
    }
    if (this.reportService[field]() === next) return;
    this.reportService[field].set(next);
    if (this.numberFilterTimer) clearTimeout(this.numberFilterTimer);
    const isRowsField = field === 'minRows' || field === 'maxRows';
    if ((isRowsField && this.rowsRangeInvalid()) || (!isRowsField && this.sizeRangeInvalid())) {
      this.numberFilterTimer = null;
      return;
    }
    this.numberFilterTimer = setTimeout(() => {
      this.numberFilterTimer = null;
      this.reportService.applyFilterChange();
    }, 250);
  }

  openInspector(report: ReportStatusResponse): void {
    this.inspectorReport.set(report);
    this.reportService.openInspector(report.reportId);
    this.ensureDialogOpen(this.inspectorDialogRef()?.nativeElement);
  }

  closeInspector(): void {
    this.reportService.inspectorReportId.set(null);
    this.inspectorReport.set(null);
    const dlg = this.inspectorDialogRef()?.nativeElement;
    if (dlg?.open) dlg.close();
  }

  onInspectorDialogClose(): void {
    if (this.reportService.inspectorReportId() !== null) {
      this.reportService.inspectorReportId.set(null);
      this.inspectorReport.set(null);
    }
  }

  openSavedQuery(savedQueryId: string): void {
    this.closeInspector();
    this.savedQueryService.openDrawer(savedQueryId);
    this.layout.showSaved();
  }

  download(report: ReportStatusResponse): void {
    this.reportService.download(report);
  }

  cancel(report: ReportStatusResponse): void {
    this.reportService.cancel(report.reportId);
  }

  confirmDelete(report: ReportStatusResponse): void {
    this.confirmation.confirm({
      header: 'Delete report',
      message: `Delete “${report.question}”? The generated file is removed permanently.`,
      icon: 'pi pi-exclamation-triangle',
      acceptLabel: 'Delete',
      rejectLabel: 'Cancel',
      acceptButtonStyleClass: 'p-button-danger',
      rejectButtonStyleClass: 'p-button-text',
      accept: () => this.reportService.delete(report.reportId)
    });
  }

  // ---------- Helpers ----------

  isActive(report: ReportStatusResponse): boolean {
    return isActiveReport(report);
  }

  canDownload(report: ReportStatusResponse): boolean {
    return report.status === 'READY' && !this.isExpired(report);
  }

  canDelete(report: ReportStatusResponse): boolean {
    return report.status !== 'DELETED';
  }

  isExpired(report: ReportStatusResponse): boolean {
    if (!report.expiresAt) return false;
    return new Date(report.expiresAt).getTime() <= Date.now();
  }

  isExpiringSoon(report: ReportStatusResponse): boolean {
    if (report.status !== 'READY' || !report.expiresAt) return false;
    const rem = new Date(report.expiresAt).getTime() - Date.now();
    return rem > 0 && rem <= DAY_MS;
  }

  expiresLabel(report: ReportStatusResponse): string {
    if (!report.expiresAt) return '—';
    const rem = new Date(report.expiresAt).getTime() - Date.now();
    if (rem <= 0) return this.t('reports.statusExpired', {}, 'Expired');
    const hours = Math.round(rem / HOUR_MS);
    if (hours < 24) {
      return hours <= 1
        ? this.t('reports.expiresLessHour', {}, 'Expires < 1h')
        : this.t('reports.expiresInHours', { hours }, `Expires in ${hours}h`);
    }
    const days = Math.round(rem / DAY_MS);
    return days === 0
      ? this.t('reports.expiresToday', {}, 'Expires today')
      : this.t('reports.expiresInDays', { days }, `Expires in ${days}d`);
  }

  emblemClass(report: ReportStatusResponse): string {
    if (report.status === 'FAILED') return 'failed';
    if (this.isExpired(report)) return 'expired';
    return report.format;
  }

  statusPill(report: ReportStatusResponse): { label: string; cls: string } {
    if (report.status === 'READY' && this.isExpired(report)) {
      return { label: this.t('reports.statusExpired', {}, 'Expired'), cls: '' };
    }
    switch (report.status) {
      case 'READY':
        return { label: this.t('reports.statusReady', {}, 'Ready'), cls: 'ok' };
      case 'FAILED':
        return { label: this.t('reports.statusFailed', {}, 'Failed'), cls: 'err' };
      case 'GENERATING':
        return { label: this.t('reports.statusGenerating', {}, 'Generating'), cls: 'acc' };
      case 'QUEUED':
        return { label: this.t('reports.statusQueued', {}, 'Queued'), cls: 'info' };
      case 'CANCELLED':
        return { label: this.t('reports.statusCancelled', {}, 'Cancelled'), cls: 'warn' };
      default:
        return { label: report.status, cls: '' };
    }
  }

  stageIndex(report: ReportStatusResponse): number {
    if (report.status === 'QUEUED') return 0;
    const stage = (report.progressStage || '').toUpperCase();
    if (stage === 'QUEUED') return 0;
    if (stage === 'PLANNING' || stage === 'VALIDATING') return 1;
    if (stage === 'STREAMING' || stage === 'FINALIZING') return 2;
    return 3;
  }

  progress(report: ReportStatusResponse): number {
    if (report.status === 'QUEUED') return 10;
    if (!report.estimatedScanRows) return report.status === 'GENERATING' ? 45 : 0;
    return Math.max(12, Math.min(96, Math.round((report.rowCount / report.estimatedScanRows) * 100)));
  }

  formatBytes(bytes: number): string {
    if (!bytes || bytes <= 0) return '—';
    const units = ['B', 'KiB', 'MiB', 'GiB'];
    let value = bytes;
    let unit = 0;
    while (value >= 1024 && unit < units.length - 1) {
      value /= 1024;
      unit++;
    }
    return `${value.toFixed(unit === 0 ? 0 : 1)} ${units[unit]}`;
  }

  formatCount(count: number | null | undefined): string {
    return this.layout.formatNumber(count);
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
    if (!iso) return '—';
    const then = new Date(iso).getTime();
    if (Number.isNaN(then)) return '';
    const mins = Math.floor(Math.max(0, Date.now() - then) / 60_000);
    if (mins < 1) return this.t('common.justNow', {}, 'just now');
    if (mins < 60) return this.t('common.minutesAgo', { count: mins }, `${mins}m ago`);
    const hours = Math.floor(mins / 60);
    if (hours < 24) return this.t('common.hoursAgo', { count: hours }, `${hours}h ago`);
    return this.t('common.daysAgo', { count: Math.floor(hours / 24) }, `${Math.floor(hours / 24)}d ago`);
  }

  private dateBucket(iso: string): string {
    const then = new Date(iso).getTime();
    if (Number.isNaN(then)) return this.t('reports.bucketOlder', {}, 'Older');
    const now = new Date();
    const startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
    if (then >= startOfToday) return this.t('reports.bucketToday', {}, 'Today');
    const startOfYesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1).getTime();
    if (then >= startOfYesterday) return this.t('reports.bucketYesterday', {}, 'Yesterday');
    const startOfWeek = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 6).getTime();
    if (then >= startOfWeek) return this.t('reports.bucketThisWeek', {}, 'This week');
    return this.t('reports.bucketOlder', {}, 'Older');
  }

  private ensureDialogOpen(dlg: HTMLDialogElement | undefined): void {
    if (!dlg || dlg.open) return;
    if (typeof dlg.showModal === 'function') {
      dlg.showModal();
    } else {
      dlg.setAttribute('open', '');
    }
  }
}
