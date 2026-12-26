import { CommonModule } from '@angular/common';
import {
  Component,
  EventEmitter,
  Input,
  Output,
  ViewChild,
  computed,
  effect,
  inject,
  signal
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { asapScheduler, observeOn, skip } from 'rxjs';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { ChartModule, UIChart } from 'primeng/chart';
import { QueryResult } from '../../core/models/nabeh.models';
import { LayoutService } from '../../core/services/layout.service';
import { ThemeService } from '../../core/services/theme.service';
import {
  ALL_MEASURES_VALUE,
  ChartExportHandle,
  ChartNotice,
  ChartSpec,
  ChartType
} from '../../core/charts/chart.models';
import {
  ChartJsView,
  buildChartJsConfig,
  readChartPalette,
  unitTitleLabel
} from '../../core/charts/chart-config-builder';
import { ChartExportService } from '../../core/charts/chart-export.service';

let nextChartInstanceId = 1;

const CHART_TYPE_META: Record<ChartType, { key: string; fallback: string; icon: string }> = {
  bar: { key: 'chart.typeBar', fallback: 'Bar', icon: 'pi-chart-bar' },
  'horizontal-bar': { key: 'chart.typeHorizontalBar', fallback: 'Horizontal', icon: 'pi-align-left' },
  'stacked-bar': { key: 'chart.typeStackedBar', fallback: 'Stacked', icon: 'pi-bars' },
  line: { key: 'chart.typeLine', fallback: 'Line', icon: 'pi-chart-line' },
  area: { key: 'chart.typeArea', fallback: 'Area', icon: 'pi-wave-pulse' },
  donut: { key: 'chart.typeDonut', fallback: 'Donut', icon: 'pi-chart-pie' },
  scatter: { key: 'chart.typeScatter', fallback: 'Scatter', icon: 'pi-braille' }
};

const NOTICE_KEY_MAP: Record<ChartNotice['code'], string> = {
  PARTIAL_PAGINATED: 'chart.noticePartialPaginated',
  PARTIAL_WITH_TOTAL: 'chart.noticePartialWithTotal',
  STORED_PREVIEW: 'chart.noticeStoredPreview',
  CATEGORY_CAPPED: 'chart.noticeCategoryCapped',
  TIME_POINTS_CAPPED: 'chart.noticeTimePointsCapped',
  POINTS_CAPPED: 'chart.noticePointsCapped',
  CHRONOLOGICAL_SORT: 'chart.noticeChronologicalSort'
};

@Component({
  selector: 'nabeh-result-chart',
  standalone: true,
  imports: [CommonModule, FormsModule, ChartModule, TranslocoPipe],
  templateUrl: './result-chart.component.html',
  styleUrls: ['./result-chart.component.scss']
})
export class ResultChartComponent implements ChartExportHandle {
  readonly layout = inject(LayoutService);
  private readonly themeService = inject(ThemeService);
  private readonly exportService = inject(ChartExportService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  readonly captionId = `nabeh-chart-caption-${nextChartInstanceId++}`;
  readonly allMeasuresValue = ALL_MEASURES_VALUE;

  private readonly _result = signal<QueryResult | null>(null);
  private readonly _spec = signal<ChartSpec | null>(null);
  private readonly _expanded = signal(false);
  private readonly _selectedType = signal<ChartType | null>(null);
  private readonly _selectedMeasure = signal<string | null>(null);
  private readonly _selectedDimension = signal<string | null>(null);
  private readonly translationTick = signal(0);

  @Input({ required: true })
  set result(value: QueryResult) {
    this._result.set(value);
  }

  @Input({ required: true })
  set spec(value: ChartSpec) {
    this._spec.set(value);
  }

  @Input()
  set expanded(value: boolean) {
    this._expanded.set(!!value);
  }

  @Input()
  set selectedType(value: ChartType | null | undefined) {
    this._selectedType.set(value ?? null);
  }

  @Input()
  set selectedMeasure(value: string | null | undefined) {
    this._selectedMeasure.set(value ?? null);
  }

  @Input()
  set selectedDimension(value: string | null | undefined) {
    this._selectedDimension.set(value ?? null);
  }

  @Output() typeChange = new EventEmitter<ChartType>();
  @Output() measureChange = new EventEmitter<string | null>();
  @Output() dimensionChange = new EventEmitter<string | null>();

  @ViewChild('primeChart') primeChart?: UIChart;

  readonly effectiveType = computed<ChartType>(() => {
    const spec = this._spec();
    if (!spec) return 'bar';
    const picked = this._selectedType();
    if (picked && spec.allowedTypes.includes(picked)) return picked;
    return spec.defaultType;
  });

  readonly showTypeSwitcher = computed(() => (this._spec()?.allowedTypes.length ?? 0) > 1);
  readonly showMeasurePicker = computed(() => {
    const spec = this._spec();
    return !!spec && !spec.seriesPivotCol && spec.defaultType !== 'scatter' && spec.candidateMeasures.length > 1;
  });
  readonly showDimensionPicker = computed(() => (this._spec()?.candidateDimensions.length ?? 0) > 1);
  readonly dimensionOptions = computed(() => this._spec()?.candidateDimensions ?? []);
  readonly showToolbar = computed(
    () => this.showTypeSwitcher() || this.showMeasurePicker() || this.showDimensionPicker()
  );

  readonly activeMeasureValue = computed<string>(() => {
    const spec = this._spec();
    if (!spec) return '';
    const picked = this._selectedMeasure();
    if (picked === ALL_MEASURES_VALUE && spec.scaleCompatibleAll) {
      return ALL_MEASURES_VALUE;
    }
    if (picked && spec.candidateMeasures.some(m => m.name === picked)) {
      return picked;
    }
    if (spec.scaleCompatibleAll && spec.activeMeasures.length > 1) {
      return ALL_MEASURES_VALUE;
    }
    return spec.activeMeasures[0]?.name ?? '';
  });

  readonly activeDimensionValue = computed<string>(() => {
    const spec = this._spec();
    if (!spec) return '';
    const picked = this._selectedDimension();
    if (picked && spec.candidateDimensions.some(d => d.name === picked)) {
      return picked;
    }
    return spec.dimensionCol?.name ?? '';
  });

  readonly measureOptions = computed<{ value: string; label: string }[]>(() => {
    this.layout.locale();
    this.translationTick();
    const spec = this._spec();
    if (!spec) return [];
    const items: { value: string; label: string }[] = [];
    if (spec.scaleCompatibleAll) {
      items.push({
        value: ALL_MEASURES_VALUE,
        label: this.t('chart.allMeasures', {}, 'All metrics')
      });
    }
    const list = spec.scaleCompatibleAll ? spec.candidateMeasures.slice(0, 4) : spec.candidateMeasures;
    for (const m of list) {
      const unitSuffix = unitTitleLabel(m.unit);
      items.push({
        value: m.name,
        label: unitSuffix ? `${m.label} (${unitSuffix})` : m.label
      });
    }
    return items;
  });

  readonly palette = computed(() => {
    this.themeService.currentTheme();
    return readChartPalette();
  });

  readonly chartView = computed<ChartJsView>(() => {
    const spec = this._spec()!;
    const result = this._result()!;
    this.layout.locale();
    this.translationTick();
    const palette = this.palette();
    const isRtl = this.layout.direction() === 'rtl';
    const isNarrow = this.layout.narrow();
    const reducedMotion =
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches;

    return buildChartJsConfig({
      effectiveType: this.effectiveType(),
      spec,
      rows: result.rows ?? [],
      palette,
      formatLocale: this.layout.formatLocale(),
      isRtl,
      isNarrow,
      reducedMotion,
      totalLabel: this.t('chart.total', {}, 'Total'),
      nullLabel: this.t('chart.nullLabel', {}, '(empty)')
    });
  });

  readonly chartHeight = computed<string>(() => {
    const expanded = this._expanded();
    const type = this.effectiveType();
    const count = this.chartView().plottedCount;
    if (type === 'horizontal-bar') {
      const px = count * 32 + (expanded ? 72 : 64);
      const min = expanded ? 260 : 200;
      const max = expanded ? 560 : 420;
      return `${Math.max(min, Math.min(max, px))}px`;
    }
    return expanded ? '440px' : '300px';
  });

  readonly notices = computed<{ code: string; text: string }[]>(() => {
    this.layout.locale();
    this.translationTick();
    const spec = this._spec();
    if (!spec?.notices?.length) return [];
    return spec.notices.map(n => ({
      code: n.code,
      text: this.t(NOTICE_KEY_MAP[n.code], n.params, this.noticeFallback(n))
    }));
  });

  readonly ariaSummary = computed<string>(() => {
    this.layout.locale();
    this.translationTick();
    const spec = this._spec();
    if (!spec) return '';
    const type = this.effectiveType();
    const count = this.chartView().plottedCount;
    if (type === 'scatter') {
      const mX = spec.activeMeasures[0]?.label ?? '';
      const mY = spec.activeMeasures[1]?.label ?? '';
      return this.t(
        'chart.ariaScatterSummary',
        { xMeasure: mX, yMeasure: mY, count },
        `Scatter chart of ${mY} versus ${mX}, ${count} points.`
      );
    }
    const typeLabel = this.typeLabel(type);
    const measures = spec.activeMeasures.map(m => m.label).join(', ');
    const dimension = spec.dimensionCol?.label ?? '';
    const unit = spec.activeMeasures.length === 1 ? unitTitleLabel(spec.activeMeasures[0].unit) : null;
    if (unit) {
      return this.t(
        'chart.ariaSummaryWithUnit',
        { type: typeLabel, measures, dimension, count, unit },
        `${typeLabel} chart of ${measures} by ${dimension}, ${count} points, in ${unit}.`
      );
    }
    return this.t(
      'chart.ariaSummary',
      { type: typeLabel, measures, dimension, count },
      `${typeLabel} chart of ${measures} by ${dimension}, ${count} points.`
    );
  });

  readonly typeButtons = computed<{ type: ChartType; label: string; icon: string }[]>(() => {
    this.layout.locale();
    this.translationTick();
    const allowed = this._spec()?.allowedTypes ?? [];
    return allowed.map(type => ({
      type,
      label: this.typeLabel(type),
      icon: CHART_TYPE_META[type].icon
    }));
  });

  constructor() {
    this.transloco?.langChanges$
      .pipe(skip(1), observeOn(asapScheduler), takeUntilDestroyed())
      .subscribe(() => this.translationTick.update(v => v + 1));
    this.transloco?.events$
      .pipe(observeOn(asapScheduler), takeUntilDestroyed())
      .subscribe(event => {
        if (event.type === 'translationLoadSuccess') {
          this.translationTick.update(v => v + 1);
        }
      });

    effect(onCleanup => {
      this._expanded();
      this.effectiveType();
      if (typeof requestAnimationFrame === 'undefined') return;
      const rafId = requestAnimationFrame(() => {
        this.primeChart?.chart?.resize?.();
      });
      const timerId = setTimeout(() => {
        this.primeChart?.chart?.resize?.();
      }, 240);
      onCleanup(() => {
        cancelAnimationFrame(rafId);
        clearTimeout(timerId);
      });
    });
  }

  selectType(type: ChartType): void {
    this._selectedType.set(type);
    this.typeChange.emit(type);
  }

  onMeasureSelect(value: string): void {
    this._selectedMeasure.set(value || null);
    this.measureChange.emit(value || null);
  }

  onDimensionSelect(value: string): void {
    this._selectedDimension.set(value || null);
    this.dimensionChange.emit(value || null);
  }

  exportPng(): void {
    const canvas: HTMLCanvasElement | undefined = this.primeChart?.getCanvas?.();
    const bg = this.palette().surface;
    this.exportService.exportCanvasAsPng(canvas, bg);
  }

  typeLabel(type: ChartType): string {
    const meta = CHART_TYPE_META[type];
    return this.t(meta.key, {}, meta.fallback);
  }

  private t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const val = this.transloco.translate(key, params);
    return val && val !== key ? val : fallback;
  }

  private noticeFallback(n: ChartNotice): string {
    switch (n.code) {
      case 'PARTIAL_PAGINATED':
        return `Plotted from ${n.params['shown']} loaded rows (more rows available).`;
      case 'PARTIAL_WITH_TOTAL':
        return `Plotted from rows ${n.params['start']}–${n.params['end']} of ${n.params['total']}.`;
      case 'STORED_PREVIEW':
        return `Plotted from stored preview (${n.params['shown']} of ${n.params['total']} rows).`;
      case 'CATEGORY_CAPPED':
        return `Showing first ${n.params['shown']} of ${n.params['total']} categories — switch to Table to view all.`;
      case 'TIME_POINTS_CAPPED':
        return `Showing latest ${n.params['shown']} of ${n.params['total']} points — switch to Table to view all.`;
      case 'POINTS_CAPPED':
        return `Showing first ${n.params['shown']} of ${n.params['total']} points — switch to Table to view all.`;
      case 'CHRONOLOGICAL_SORT':
        return 'Sorted chronologically for display.';
    }
  }
}
