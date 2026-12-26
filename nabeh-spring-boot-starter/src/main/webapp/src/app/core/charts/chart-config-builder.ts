import type { ChartData, ChartDataset, ChartOptions, Plugin } from 'chart.js';
import {
  ChartSpec,
  ChartType,
  ClassifiedColumn,
  PrimeChartType,
  TemporalGranularity,
  UnitKind
} from './chart.models';
import { toPrimeChartType } from './chart-inferrer';
import { getRawCell, parseNumericValue, parseTemporalOrderKey } from './column-classifier';

export interface ChartPalette {
  series: string[];
  grid: string;
  axis: string;
  neg: string;
  text: string;
  muted: string;
  surface: string;
  fontFamily: string;
}

export interface ChartBuildInput {
  effectiveType: ChartType;
  spec: ChartSpec;
  rows: Record<string, any>[];
  palette: ChartPalette;
  formatLocale: string;
  isRtl: boolean;
  isNarrow: boolean;
  reducedMotion: boolean;
  totalLabel: string;
  nullLabel: string;
}

export interface ChartJsView {
  primeType: PrimeChartType;
  data: ChartData;
  options: ChartOptions;
  plugins: Plugin[];
  plottedCount: number;
}

const DEFAULT_LIGHT_PALETTE: ChartPalette = {
  series: ['#4f46e5', '#0f766e', '#b45309', '#be123c', '#0369a1', '#6d28d9', '#15803d', '#475569'],
  grid: '#e2e8f0',
  axis: '#cbd5e1',
  neg: '#b91c1c',
  text: '#0f172a',
  muted: '#64748b',
  surface: '#ffffff',
  fontFamily: 'ui-sans-serif, system-ui, "Segoe UI", "Noto Sans Arabic", sans-serif'
};

const MAX_VERTICAL_CATEGORIES = 20;
const MAX_HORIZONTAL_CATEGORIES = 25;
const MAX_TIME_POINTS = 200;
const MAX_SCATTER_POINTS = 200;
const MAX_TICK_CHARS = 18;
const MS_48H = 48 * 3600 * 1000;
const MS_366D = 366 * 24 * 3600 * 1000;

export function readChartPalette(): ChartPalette {
  if (typeof document === 'undefined' || typeof getComputedStyle !== 'function') {
    return { ...DEFAULT_LIGHT_PALETTE, series: [...DEFAULT_LIGHT_PALETTE.series] };
  }
  const style = getComputedStyle(document.documentElement);
  const host = document.body || document.documentElement;
  const probe = document.createElement('span');
  probe.style.position = 'fixed';
  probe.style.visibility = 'hidden';
  probe.style.pointerEvents = 'none';
  probe.style.inlineSize = '0';
  probe.style.blockSize = '0';
  host.appendChild(probe);

  try {
    const pickRaw = (name: string, fallback: string) => {
      const val = style.getPropertyValue(name).trim();
      return val || fallback;
    };
    const pickColor = (name: string, fallback: string) => {
      probe.style.color = '';
      probe.style.color = `var(${name}, ${fallback})`;
      if (!probe.style.color) {
        return fallback;
      }
      const resolved = getComputedStyle(probe).color.trim();
      return resolved && !resolved.includes('var(') ? resolved : fallback;
    };
    return {
      series: [
        pickColor('--nb-chart-1', DEFAULT_LIGHT_PALETTE.series[0]),
        pickColor('--nb-chart-2', DEFAULT_LIGHT_PALETTE.series[1]),
        pickColor('--nb-chart-3', DEFAULT_LIGHT_PALETTE.series[2]),
        pickColor('--nb-chart-4', DEFAULT_LIGHT_PALETTE.series[3]),
        pickColor('--nb-chart-5', DEFAULT_LIGHT_PALETTE.series[4]),
        pickColor('--nb-chart-6', DEFAULT_LIGHT_PALETTE.series[5]),
        pickColor('--nb-chart-7', DEFAULT_LIGHT_PALETTE.series[6]),
        pickColor('--nb-chart-8', DEFAULT_LIGHT_PALETTE.series[7])
      ],
      grid: pickColor('--nb-chart-grid', DEFAULT_LIGHT_PALETTE.grid),
      axis: pickColor('--nb-chart-axis', DEFAULT_LIGHT_PALETTE.axis),
      neg: pickColor('--nb-chart-neg', DEFAULT_LIGHT_PALETTE.neg),
      text: pickColor('--nb-text', DEFAULT_LIGHT_PALETTE.text),
      muted: pickColor('--nb-muted', DEFAULT_LIGHT_PALETTE.muted),
      surface: pickColor('--nb-surface', DEFAULT_LIGHT_PALETTE.surface),
      fontFamily: pickRaw('--nabeh-font-sans', DEFAULT_LIGHT_PALETTE.fontFamily)
    };
  } finally {
    probe.remove();
  }
}

export function withAlpha(color: string, alpha: number): string {
  const c = color.trim();
  const hex = c.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
  if (hex) {
    const raw = hex[1];
    const full = raw.length === 3 ? raw.split('').map(ch => ch + ch).join('') : raw;
    const r = parseInt(full.slice(0, 2), 16);
    const g = parseInt(full.slice(2, 4), 16);
    const b = parseInt(full.slice(4, 6), 16);
    return `rgba(${r}, ${g}, ${b}, ${alpha})`;
  }
  const rgb = c.match(/^rgb\(\s*(\d+)[,\s]+(\d+)[,\s]+(\d+)\s*\)$/i);
  if (rgb) {
    return `rgba(${rgb[1]}, ${rgb[2]}, ${rgb[3]}, ${alpha})`;
  }
  return c;
}

export function unitTitleLabel(unit: UnitKind): string | null {
  switch (unit.kind) {
    case 'iso_currency':
      return unit.code;
    case 'suffix':
      return unit.label;
    case 'percent':
      return '%';
    case 'generic_currency':
    case 'none':
    default:
      return null;
  }
}

export function formatChartNumber(
  value: number,
  unit: UnitKind,
  formatLocale: string,
  compact: boolean
): string {
  if (!Number.isFinite(value)) return '—';
  const locale = formatLocale || 'en-GB';

  if (compact) {
    if (unit.kind === 'percent' && unit.scale === '0_to_1') {
      try {
        return new Intl.NumberFormat(locale, {
          style: 'percent',
          maximumFractionDigits: 1,
          numberingSystem: 'latn'
        }).format(value);
      } catch {
        return `${(value * 100).toFixed(1)}%`;
      }
    }
    try {
      const formatted = new Intl.NumberFormat(locale, {
        notation: 'compact',
        maximumFractionDigits: 1,
        numberingSystem: 'latn'
      }).format(value);
      return unit.kind === 'percent' ? `${formatted}%` : formatted;
    } catch {
      return unit.kind === 'percent' ? `${value}%` : String(value);
    }
  }

  try {
    switch (unit.kind) {
      case 'iso_currency':
        return new Intl.NumberFormat(locale, {
          style: 'currency',
          currency: unit.code,
          numberingSystem: 'latn'
        }).format(value);
      case 'generic_currency':
        return new Intl.NumberFormat(locale, {
          minimumFractionDigits: 2,
          maximumFractionDigits: 2,
          numberingSystem: 'latn'
        }).format(value);
      case 'percent':
        if (unit.scale === '0_to_1') {
          return new Intl.NumberFormat(locale, {
            style: 'percent',
            maximumFractionDigits: 1,
            numberingSystem: 'latn'
          }).format(value);
        }
        return `${new Intl.NumberFormat(locale, {
          maximumFractionDigits: 1,
          numberingSystem: 'latn'
        }).format(value)}%`;
      case 'suffix':
        return `${new Intl.NumberFormat(locale, {
          maximumFractionDigits: 2,
          numberingSystem: 'latn'
        }).format(value)} ${unit.label}`;
      case 'none':
      default:
        return new Intl.NumberFormat(locale, {
          maximumFractionDigits: 2,
          numberingSystem: 'latn'
        }).format(value);
    }
  } catch {
    if (unit.kind === 'iso_currency') return `${value} ${unit.code}`;
    if (unit.kind === 'percent') return `${unit.scale === '0_to_1' ? value * 100 : value}%`;
    if (unit.kind === 'suffix') return `${value} ${unit.label}`;
    return String(value);
  }
}

export function formatTemporalLabel(
  raw: unknown,
  granularity: TemporalGranularity | undefined,
  formatLocale: string,
  spanMs: number,
  nullLabel: string
): string {
  if (raw === null || raw === undefined) return nullLabel;
  const text = String(raw).trim();
  if (!text) return nullLabel;

  const locale = formatLocale || 'en-GB';
  try {
    if (granularity === 'year' || granularity === 'quarter' || granularity === 'week') {
      return text;
    }
    if (granularity === 'month') {
      const m = text.match(/^(\d{4})-(0[1-9]|1[0-2])$/);
      if (m) {
        const dt = new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, 15));
        return new Intl.DateTimeFormat(locale, {
          month: 'short',
          year: 'numeric',
          timeZone: 'UTC',
          numberingSystem: 'latn'
        }).format(dt);
      }
      return text;
    }
    if (granularity === 'month_of_year') {
      const asNum = Number(text);
      if (Number.isInteger(asNum) && asNum >= 1 && asNum <= 12) {
        const dt = new Date(Date.UTC(2024, asNum - 1, 15));
        return new Intl.DateTimeFormat(locale, {
          month: 'short',
          timeZone: 'UTC',
          numberingSystem: 'latn'
        }).format(dt);
      }
      return text;
    }
    const normalized = text.includes(' ') && !text.includes('T') ? text.replace(' ', 'T') : text;
    const ms = Date.parse(normalized);
    if (!Number.isFinite(ms)) return text;
    const dt = new Date(ms);
    if (granularity === 'datetime' && spanMs <= MS_48H) {
      return new Intl.DateTimeFormat(locale, {
        month: 'short',
        day: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
        numberingSystem: 'latn'
      }).format(dt);
    }
    return new Intl.DateTimeFormat(locale, {
      month: 'short',
      day: 'numeric',
      ...(spanMs > MS_366D ? { year: 'numeric' } : {}),
      ...(granularity === 'day' ? { timeZone: 'UTC' } : {}),
      numberingSystem: 'latn'
    }).format(dt);
  } catch {
    return text;
  }
}

export function truncateLabel(label: string, max = MAX_TICK_CHARS): string {
  return label.length > max ? `${label.slice(0, max - 1)}…` : label;
}

/** Division-by-zero safe zero-baseline heuristic for line charts (§7.4). */
export function shouldLineBeginAtZero(minVal: number, maxVal: number): boolean {
  return (
    (minVal < 0 && maxVal > 0) ||
    (minVal >= 0 && (maxVal === 0 || minVal < maxVal * 0.65)) ||
    (maxVal <= 0 && (minVal === 0 || Math.abs(maxVal) < Math.abs(minVal) * 0.65))
  );
}

export function createDonutCenterPlugin(
  unit: UnitKind,
  formatLocale: string,
  totalLabel: string,
  palette: ChartPalette
): Plugin<'doughnut'> {
  return {
    id: 'nabehDonutCenter',
    afterDraw(chart) {
      const meta = chart.getDatasetMeta(0);
      if (!meta?.data?.length) return;
      const rawData = chart.data.datasets?.[0]?.data ?? [];
      let sum = 0;
      for (let i = 0; i < rawData.length; i++) {
        if (!chart.getDataVisibility(i)) continue;
        const v = Number(rawData[i]);
        if (Number.isFinite(v)) sum += v;
      }
      const { ctx, chartArea } = chart;
      if (!chartArea) return;
      const cx = (chartArea.left + chartArea.right) / 2;
      const cy = (chartArea.top + chartArea.bottom) / 2;

      const totalStr = formatChartNumber(sum, unit, formatLocale, true);
      const subtitle = unitTitleLabel(unit) ? `${totalLabel} (${unitTitleLabel(unit)})` : totalLabel;

      ctx.save();
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillStyle = palette.text;
      ctx.font = `700 20px ${palette.fontFamily}`;
      ctx.fillText(totalStr, cx, cy - 8);
      ctx.fillStyle = palette.muted;
      ctx.font = `500 11px ${palette.fontFamily}`;
      ctx.fillText(subtitle, cx, cy + 12);
      ctx.restore();
    }
  };
}

function cellLabel(raw: unknown, nullLabel: string): string {
  if (raw === null || raw === undefined) return nullLabel;
  const s = String(raw).trim();
  return s === '' ? nullLabel : s;
}

function computeSpanMs(rows: Record<string, any>[], timeCol: ClassifiedColumn): number {
  let minMs = Infinity;
  let maxMs = -Infinity;
  for (const row of rows) {
    const key = parseTemporalOrderKey(getRawCell(row, timeCol.name), timeCol.temporalGranularity);
    if (key === null) continue;
    if (key < minMs) minMs = key;
    if (key > maxMs) maxMs = key;
  }
  if (!Number.isFinite(minMs) || !Number.isFinite(maxMs)) return 0;
  return maxMs - minMs;
}

function sortRowsChronologically(
  rows: Record<string, any>[],
  timeCol: ClassifiedColumn
): Record<string, any>[] {
  return rows
    .map((row, idx) => ({
      row,
      idx,
      key: parseTemporalOrderKey(getRawCell(row, timeCol.name), timeCol.temporalGranularity)
    }))
    .sort((a, b) => {
      if (a.key !== null && b.key !== null) return a.key - b.key;
      if (a.key !== null) return -1;
      if (b.key !== null) return 1;
      return a.idx - b.idx;
    })
    .map(entry => entry.row);
}

function axisTitle(measure: ClassifiedColumn): string {
  const unitLabel = unitTitleLabel(measure.unit);
  return unitLabel ? `${measure.label} (${unitLabel})` : measure.label;
}

function collectValuesMinMax(datasets: ChartDataset[]): { minVal: number; maxVal: number } {
  let minVal = Infinity;
  let maxVal = -Infinity;
  for (const ds of datasets) {
    for (const v of ds.data) {
      if (typeof v === 'number' && Number.isFinite(v)) {
        if (v < minVal) minVal = v;
        if (v > maxVal) maxVal = v;
      }
    }
  }
  if (!Number.isFinite(minVal) || !Number.isFinite(maxVal)) {
    return { minVal: 0, maxVal: 0 };
  }
  return { minVal, maxVal };
}

export function buildChartJsConfig(input: ChartBuildInput): ChartJsView {
  const {
    effectiveType,
    spec,
    rows,
    palette,
    formatLocale,
    isRtl,
    isNarrow,
    reducedMotion,
    totalLabel,
    nullLabel
  } = input;

  const primeType = toPrimeChartType(effectiveType);
  const animation = reducedMotion ? false : { duration: 220 };
  const isTemporalDimension = spec.dimensionCol?.role === 'temporal';
  const dimCol = spec.dimensionCol;
  const pivotCol = spec.seriesPivotCol;
  const primaryMeasure = spec.activeMeasures[0];
  const primaryUnit = primaryMeasure?.unit ?? { kind: 'none' };

  const baseTooltip = {
    rtl: isRtl,
    textDirection: (isRtl ? 'rtl' : 'ltr') as 'rtl' | 'ltr',
    backgroundColor: palette.surface,
    titleColor: palette.text,
    bodyColor: palette.text,
    borderColor: palette.axis,
    borderWidth: 1,
    padding: 10,
    cornerRadius: 8,
    titleFont: { family: palette.fontFamily, weight: 600 as const, size: 12 },
    bodyFont: { family: palette.fontFamily, size: 12 }
  };

  const baseLegend = {
    rtl: isRtl,
    textDirection: (isRtl ? 'rtl' : 'ltr') as 'rtl' | 'ltr',
    labels: {
      color: palette.text,
      font: { family: palette.fontFamily, size: 12 },
      boxWidth: 10,
      boxHeight: 10,
      usePointStyle: true,
      pointStyle: 'circle' as const,
      padding: 12
    }
  };

  // --- SCATTER (R5) ---
  if (effectiveType === 'scatter') {
    const mX = spec.activeMeasures[0];
    const mY = spec.activeMeasures[1] ?? spec.activeMeasures[0];
    const sliced = rows.slice(0, MAX_SCATTER_POINTS);
    const points = sliced
      .map(row => {
        const x = parseNumericValue(getRawCell(row, mX.name));
        const y = parseNumericValue(getRawCell(row, mY.name));
        if (x === null || y === null) return null;
        return { x, y };
      })
      .filter((p): p is { x: number; y: number } => p !== null);

    return {
      primeType: 'scatter',
      plottedCount: points.length,
      plugins: [],
      data: {
        datasets: [
          {
            label: `${mY.label} vs ${mX.label}`,
            data: points,
            backgroundColor: withAlpha(palette.series[0], 0.72),
            borderColor: palette.series[0],
            borderWidth: 1,
            pointRadius: 4.5,
            pointHoverRadius: 6.5
          }
        ]
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        animation,
        interaction: { mode: 'nearest', intersect: true },
        plugins: {
          legend: { display: false },
          tooltip: {
            ...baseTooltip,
            callbacks: {
              title: () => `${mY.label} vs ${mX.label}`,
              label: ctx => {
                const raw = ctx.raw as { x: number; y: number };
                const xStr = formatChartNumber(raw.x, mX.unit, formatLocale, false);
                const yStr = formatChartNumber(raw.y, mY.unit, formatLocale, false);
                return `${mX.label}: ${xStr} · ${mY.label}: ${yStr}`;
              }
            }
          }
        },
        scales: {
          x: {
            type: 'linear',
            reverse: false, // Standard Cartesian LTR (D10)
            grid: { color: palette.grid },
            border: { color: palette.axis },
            title: { display: true, text: axisTitle(mX), color: palette.muted, font: { family: palette.fontFamily, size: 11 } },
            ticks: {
              color: palette.muted,
              font: { family: palette.fontFamily, size: 11 },
              callback: value => formatChartNumber(Number(value), mX.unit, formatLocale, true)
            }
          },
          y: {
            type: 'linear',
            position: 'left', // Standard Cartesian LTR (D10)
            grid: { color: palette.grid },
            border: { color: palette.axis },
            title: { display: true, text: axisTitle(mY), color: palette.muted, font: { family: palette.fontFamily, size: 11 } },
            ticks: {
              color: palette.muted,
              font: { family: palette.fontFamily, size: 11 },
              callback: value => formatChartNumber(Number(value), mY.unit, formatLocale, true)
            }
          }
        }
      }
    };
  }

  // --- Prepare labels & datasets for categorical / temporal charts ---
  let fullLabels: string[] = [];
  let datasets: ChartDataset[] = [];
  const datasetUnits: UnitKind[] = [];

  if (pivotCol && dimCol) {
    // Pivoted (R1b or R2)
    const seriesKeys: string[] = [];
    const seenSeries = new Set<string>();
    for (const row of rows) {
      const sk = cellLabel(getRawCell(row, pivotCol.name), nullLabel);
      if (!seenSeries.has(sk)) {
        seenSeries.add(sk);
        seriesKeys.push(sk);
      }
    }

    const orderedRows = isTemporalDimension ? sortRowsChronologically(rows, dimCol) : rows;
    const rawDimKeys: string[] = [];
    const rawDimByKey = new Map<string, unknown>();
    const seenDim = new Set<string>();
    for (const row of orderedRows) {
      const raw = getRawCell(row, dimCol.name);
      const dk = cellLabel(raw, nullLabel);
      if (!seenDim.has(dk)) {
        seenDim.add(dk);
        rawDimKeys.push(dk);
        rawDimByKey.set(dk, raw);
      }
    }

    const cappedDimKeys = isTemporalDimension
      ? rawDimKeys.length > MAX_TIME_POINTS
        ? rawDimKeys.slice(-MAX_TIME_POINTS)
        : rawDimKeys
      : rawDimKeys.slice(0, effectiveType === 'horizontal-bar' ? MAX_HORIZONTAL_CATEGORIES : MAX_VERTICAL_CATEGORIES);

    const spanMs = isTemporalDimension ? computeSpanMs(orderedRows, dimCol) : 0;
    fullLabels = cappedDimKeys.map(dk =>
      isTemporalDimension
        ? formatTemporalLabel(rawDimByKey.get(dk), dimCol.temporalGranularity, formatLocale, spanMs, nullLabel)
        : dk
    );

    const valueMap = new Map<string, number>();
    for (const row of orderedRows) {
      const dk = cellLabel(getRawCell(row, dimCol.name), nullLabel);
      const sk = cellLabel(getRawCell(row, pivotCol.name), nullLabel);
      const num = parseNumericValue(getRawCell(row, primaryMeasure.name));
      if (num !== null) {
        valueMap.set(`${dk}\u0001${sk}`, num);
      }
    }

    datasets = seriesKeys.map((sk, idx) => {
      const color = palette.series[idx % palette.series.length];
      datasetUnits.push(primaryMeasure.unit);
      const values = cappedDimKeys.map(dk => valueMap.get(`${dk}\u0001${sk}`) ?? null);
      if (effectiveType === 'line' || effectiveType === 'area') {
        return {
          label: sk,
          data: values,
          borderColor: color,
          backgroundColor: effectiveType === 'area' ? withAlpha(color, 0.15) : color,
          borderWidth: 2,
          tension: 0.25,
          fill: effectiveType === 'area' ? 'origin' : false,
          spanGaps: false,
          pointRadius: cappedDimKeys.length <= 24 ? 3.5 : 0,
          pointHoverRadius: 5.5
        } as ChartDataset;
      }
      return {
        label: sk,
        data: values,
        backgroundColor: color,
        borderColor: color,
        borderRadius: effectiveType === 'stacked-bar' ? 0 : 6,
        maxBarThickness: effectiveType === 'horizontal-bar' ? 28 : 44
      } as ChartDataset;
    });
  } else if (dimCol) {
    // Wide (R1a, R3, R4)
    const orderedRows = isTemporalDimension ? sortRowsChronologically(rows, dimCol) : rows;
    const cappedRows = isTemporalDimension
      ? orderedRows.length > MAX_TIME_POINTS
        ? orderedRows.slice(-MAX_TIME_POINTS)
        : orderedRows
      : orderedRows.slice(
          0,
          effectiveType === 'horizontal-bar' ? MAX_HORIZONTAL_CATEGORIES : MAX_VERTICAL_CATEGORIES
        );

    const spanMs = isTemporalDimension ? computeSpanMs(cappedRows, dimCol) : 0;
    fullLabels = cappedRows.map(row => {
      const raw = getRawCell(row, dimCol.name);
      return isTemporalDimension
        ? formatTemporalLabel(raw, dimCol.temporalGranularity, formatLocale, spanMs, nullLabel)
        : cellLabel(raw, nullLabel);
    });

    datasets = spec.activeMeasures.map((m, idx) => {
      const baseColor = palette.series[idx % palette.series.length];
      datasetUnits.push(m.unit);
      const values = cappedRows.map(row => parseNumericValue(getRawCell(row, m.name)));

      if (effectiveType === 'donut') {
        return {
          label: m.label,
          data: values,
          backgroundColor: cappedRows.map((_, i) => palette.series[i % palette.series.length]),
          borderColor: palette.surface,
          borderWidth: 2,
          hoverOffset: 4
        } as ChartDataset;
      }

      if (effectiveType === 'line' || effectiveType === 'area') {
        return {
          label: m.label,
          data: values,
          borderColor: baseColor,
          backgroundColor: effectiveType === 'area' ? withAlpha(baseColor, 0.15) : baseColor,
          borderWidth: 2,
          tension: 0.25,
          fill: effectiveType === 'area' ? 'origin' : false,
          spanGaps: false,
          pointRadius: cappedRows.length <= 24 ? 3.5 : 0,
          pointHoverRadius: 5.5
        } as ChartDataset;
      }

      const isSingleSeriesBar = spec.activeMeasures.length === 1;
      const barColors = isSingleSeriesBar
        ? values.map(v => (v !== null && v < 0 ? palette.neg : baseColor))
        : baseColor;

      return {
        label: m.label,
        data: values,
        backgroundColor: barColors,
        borderColor: barColors,
        borderRadius: 6,
        maxBarThickness: effectiveType === 'horizontal-bar' ? 28 : 44
      } as ChartDataset;
    });
  }

  // --- DONUT ---
  if (effectiveType === 'donut') {
    const donutPlugin = createDonutCenterPlugin(primaryUnit, formatLocale, totalLabel, palette);
    return {
      primeType: 'doughnut',
      plottedCount: fullLabels.length,
      plugins: [donutPlugin],
      data: {
        labels: fullLabels,
        datasets
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        animation,
        cutout: '64%',
        interaction: { mode: 'nearest', intersect: true },
        plugins: {
          legend: {
            ...baseLegend,
            display: true,
            position: isNarrow ? 'bottom' : isRtl ? 'left' : 'right'
          },
          tooltip: {
            ...baseTooltip,
            callbacks: {
              title: items => (items[0] ? fullLabels[items[0].dataIndex] ?? '' : ''),
              label: ctx => {
                const val = typeof ctx.parsed === 'number' ? ctx.parsed : Number(ctx.raw);
                const formatted = formatChartNumber(val, primaryUnit, formatLocale, false);
                const allData = ctx.dataset.data as (number | null)[];
                let sum = 0;
                for (let i = 0; i < allData.length; i++) {
                  if (!ctx.chart.getDataVisibility(i)) continue;
                  const n = allData[i];
                  if (typeof n === 'number' && Number.isFinite(n)) sum += n;
                }
                const pct = sum > 0 && Number.isFinite(val) ? ` (${((val / sum) * 100).toFixed(1)}%)` : '';
                return `${ctx.label}: ${formatted}${pct}`;
              }
            }
          }
        }
      } as ChartOptions<'doughnut'> as ChartOptions
    };
  }

  // --- BAR / HORIZONTAL-BAR / STACKED-BAR / LINE / AREA ---
  const isHorizontal = effectiveType === 'horizontal-bar';
  const isStacked = effectiveType === 'stacked-bar';
  const isLineOrArea = effectiveType === 'line' || effectiveType === 'area';
  const { minVal, maxVal } = collectValuesMinMax(datasets);

  const beginAtZero =
    effectiveType === 'line' ? shouldLineBeginAtZero(minVal, maxVal) : true;

  const valueAxisGrid = {
    color: (ctx: { tick?: { value?: number } }) => (ctx.tick?.value === 0 ? palette.axis : palette.grid),
    lineWidth: (ctx: { tick?: { value?: number } }) => (ctx.tick?.value === 0 ? 1.5 : 1)
  };

  const titleUnit = unitTitleLabel(primaryUnit);
  const valueScaleConfig = {
    beginAtZero,
    stacked: isStacked,
    grid: valueAxisGrid,
    border: { display: false },
    title: titleUnit
      ? {
          display: true,
          text: titleUnit,
          color: palette.muted,
          font: { family: palette.fontFamily, size: 11 }
        }
      : { display: false },
    ticks: {
      color: palette.muted,
      maxTicksLimit: isNarrow ? 4 : 6,
      font: { family: palette.fontFamily, size: 11 },
      callback: (value: string | number) => formatChartNumber(Number(value), primaryUnit, formatLocale, true)
    }
  };

  const catScaleConfig = {
    stacked: isStacked,
    grid: { display: false },
    border: { color: palette.axis },
    ticks: {
      color: palette.muted,
      maxRotation: isHorizontal || isNarrow ? 0 : 35,
      autoSkip: true,
      maxTicksLimit: isHorizontal ? undefined : isNarrow ? 6 : 12,
      font: { family: palette.fontFamily, size: 11 },
      callback: function (_value: string | number, index: number) {
        const label = fullLabels[index] ?? '';
        return isHorizontal ? truncateLabel(label, 22) : truncateLabel(label, isNarrow ? 10 : MAX_TICK_CHARS);
      }
    }
  };

  const scales: Record<string, any> = isHorizontal
    ? {
        x: {
          ...valueScaleConfig,
          reverse: isRtl
        },
        y: {
          ...catScaleConfig,
          position: isRtl ? 'right' : 'left',
          reverse: false
        }
      }
    : {
        x: {
          ...catScaleConfig,
          reverse: isRtl && !isTemporalDimension
        },
        y: {
          ...valueScaleConfig,
          position: isRtl ? 'right' : 'left'
        }
      };

  const showLegend = datasets.length > 1;

  return {
    primeType,
    plottedCount: fullLabels.length,
    plugins: [],
    data: {
      labels: fullLabels,
      datasets
    },
    options: {
      responsive: true,
      maintainAspectRatio: false,
      animation,
      indexAxis: isHorizontal ? 'y' : 'x',
      interaction: isLineOrArea
        ? { mode: 'index', intersect: false }
        : { mode: 'nearest', intersect: true },
      plugins: {
        legend: {
          ...baseLegend,
          display: showLegend,
          position: 'bottom'
        },
        tooltip: {
          ...baseTooltip,
          callbacks: {
            title: items => (items[0] ? fullLabels[items[0].dataIndex] ?? '' : ''),
            label: ctx => {
              const rawVal = isHorizontal ? ctx.parsed.x : ctx.parsed.y;
              if (rawVal === null || rawVal === undefined || !Number.isFinite(rawVal)) {
                return `${ctx.dataset.label}: ${nullLabel}`;
              }
              const dsUnit = datasetUnits[ctx.datasetIndex] ?? primaryUnit;
              const formatted = formatChartNumber(rawVal, dsUnit, formatLocale, false);
              if (isStacked) {
                let stackTotal = 0;
                for (let di = 0; di < ctx.chart.data.datasets.length; di++) {
                  if (!ctx.chart.isDatasetVisible(di)) continue;
                  const val = Number(ctx.chart.data.datasets[di].data[ctx.dataIndex]);
                  if (Number.isFinite(val)) stackTotal += val;
                }
                const pct = stackTotal > 0 ? ` (${((rawVal / stackTotal) * 100).toFixed(1)}%)` : '';
                return `${ctx.dataset.label}: ${formatted}${pct}`;
              }
              return `${ctx.dataset.label}: ${formatted}`;
            }
          }
        }
      },
      scales
    }
  };
}
