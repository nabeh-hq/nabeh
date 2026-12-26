import { inferChartSpec } from './chart-inferrer';
import {
  buildChartJsConfig,
  ChartPalette,
  formatChartNumber,
  readChartPalette,
  shouldLineBeginAtZero,
  withAlpha
} from './chart-config-builder';
import { QueryResult } from '../models/nabeh.models';

const PALETTE: ChartPalette = {
  series: ['#4f46e5', '#0f766e', '#b45309', '#be123c', '#0369a1', '#6d28d9', '#15803d', '#475569'],
  grid: '#e2e8f0',
  axis: '#cbd5e1',
  neg: '#b91c1c',
  text: '#0f172a',
  muted: '#64748b',
  surface: '#ffffff',
  fontFamily: 'system-ui, sans-serif'
};

function makeResult(partial: Partial<QueryResult>): QueryResult {
  return { sql: '', columns: [], rows: [], rowCount: partial.rows?.length ?? 0, ...partial };
}

describe('chart-config-builder', () => {
  it('applies division-by-zero safe beginAtZero for line charts', () => {
    expect(shouldLineBeginAtZero(0, 0)).toBeTrue();
    expect(shouldLineBeginAtZero(10, 100)).toBeTrue();
    expect(shouldLineBeginAtZero(98.1, 99.4)).toBeFalse();
    expect(shouldLineBeginAtZero(-100, -90)).toBeFalse();
    expect(shouldLineBeginAtZero(-100, -10)).toBeTrue();
    expect(shouldLineBeginAtZero(-10, 50)).toBeTrue();
  });

  it('formats numbers with nu-latn digits across Arabic, ISO currency, generic currency, percent scales, and suffix units', () => {
    expect(formatChartNumber(12500, { kind: 'none' }, 'ar', true)).toMatch(/[0-9]/);
    expect(formatChartNumber(150.5, { kind: 'iso_currency', code: 'EGP' }, 'en-GB', false)).toContain('EGP');
    const generic = formatChartNumber(1234.5, { kind: 'generic_currency' }, 'en-GB', false);
    expect(generic).toBe('1,234.50');
    expect(generic).not.toContain('$');

    expect(formatChartNumber(0.15, { kind: 'percent', scale: '0_to_1' }, 'en-GB', false)).toBe('15%');
    expect(formatChartNumber(15, { kind: 'percent', scale: '0_to_100' }, 'en-GB', false)).toBe('15%');
    expect(formatChartNumber(42, { kind: 'suffix', label: 'days' }, 'en-GB', false)).toBe('42 days');
    expect(withAlpha('#4f46e5', 0.15)).toBe('rgba(79, 70, 229, 0.15)');
  });

  it('configures RTL correctly: flips categorical/horizontal bar, keeps temporal bar & line chronological, keeps scatter LTR', () => {
    // 1. Horizontal categorical bar
    const catRes = makeResult({
      sql: 'SELECT city, SUM(amount) AS total FROM t GROUP BY city',
      columns: [{ name: 'city', typeName: 'VARCHAR' }, { name: 'total', typeName: 'DECIMAL' }],
      rows: [{ city: 'Cairo', total: 100 }, { city: 'Dubai', total: 200 }]
    });
    const catSpec = inferChartSpec(catRes, null)!;
    const hView = buildChartJsConfig({
      effectiveType: 'horizontal-bar', spec: catSpec, rows: catRes.rows, palette: PALETTE,
      formatLocale: 'ar', isRtl: true, isNarrow: false, reducedMotion: true, totalLabel: 'الإجمالي', nullLabel: '(فارغ)'
    });
    expect(hView.primeType).toBe('bar');
    expect((hView.options.scales as any).y.position).toBe('right');
    expect((hView.options.scales as any).x.reverse).toBeTrue();
    expect(hView.options.animation).toBeFalse();

    // 2. Vertical categorical bar
    const vView = buildChartJsConfig({
      effectiveType: 'bar', spec: catSpec, rows: catRes.rows, palette: PALETTE,
      formatLocale: 'ar', isRtl: true, isNarrow: false, reducedMotion: false, totalLabel: 'الإجمالي', nullLabel: '(فارغ)'
    });
    expect((vView.options.scales as any).y.position).toBe('right');
    expect((vView.options.scales as any).x.reverse).toBeTrue();

    // 3. 3-year temporal bar chart MUST stay chronological (x.reverse = false) in RTL!
    const yrRes = makeResult({
      sql: 'SELECT period_year, SUM(amount) AS total_dep FROM t GROUP BY period_year',
      columns: [{ name: 'period_year', typeName: 'INT' }, { name: 'total_dep', typeName: 'DECIMAL' }],
      rows: [
        { period_year: 2024, total_dep: 10 },
        { period_year: 2025, total_dep: 20 },
        { period_year: 2026, total_dep: 30 }
      ]
    });
    const yrSpec = inferChartSpec(yrRes, null)!;
    const yrView = buildChartJsConfig({
      effectiveType: yrSpec.defaultType, spec: yrSpec, rows: yrRes.rows, palette: PALETTE,
      formatLocale: 'ar', isRtl: true, isNarrow: false, reducedMotion: false, totalLabel: 'الإجمالي', nullLabel: '(فارغ)'
    });
    expect(yrView.primeType).toBe('bar');
    expect((yrView.options.scales as any).y.position).toBe('right');
    expect((yrView.options.scales as any).x.reverse).toBeFalse();

    // 4. Donut legend flips left in RTL desktop, bottom on narrow mobile
    const dView = buildChartJsConfig({
      effectiveType: 'donut', spec: catSpec, rows: catRes.rows, palette: PALETTE,
      formatLocale: 'ar', isRtl: true, isNarrow: false, reducedMotion: false, totalLabel: 'الإجمالي', nullLabel: '(فارغ)'
    });
    expect(dView.primeType).toBe('doughnut');
    expect((dView.options.plugins as any).legend.position).toBe('left');
    expect(dView.plugins.length).toBe(1);

    // 5. Scatter stays standard Cartesian LTR
    const scRes = makeResult({
      sql: 'SELECT a, b FROM t',
      columns: [{ name: 'a', typeName: 'DOUBLE' }, { name: 'b', typeName: 'DOUBLE' }],
      rows: [{ a: 1, b: 10 }, { a: 2, b: 20 }, { a: 3, b: 30 }]
    });
    const scSpec = inferChartSpec(scRes, null)!;
    const scView = buildChartJsConfig({
      effectiveType: 'scatter', spec: scSpec, rows: scRes.rows, palette: PALETTE,
      formatLocale: 'ar', isRtl: true, isNarrow: false, reducedMotion: false, totalLabel: 'الإجمالي', nullLabel: '(فارغ)'
    });
    expect((scView.options.scales as any).y.position).toBe('left');
    expect((scView.options.scales as any).x.reverse).toBeFalse();
  });

  it('preserves null gaps on line/area and slices latest 200 chronological time points', () => {
    const rows = Array.from({ length: 220 }, (_, i) => ({
      day: new Date(Date.UTC(2025, 0, 1 + i)).toISOString().slice(0, 10),
      val: i === 210 ? null : i + 1
    }));
    const res = makeResult({
      sql: 'SELECT day, SUM(val) AS val FROM t GROUP BY day',
      columns: [{ name: 'day', typeName: 'DATE' }, { name: 'val', typeName: 'DECIMAL' }],
      rows: [...rows].reverse()
    });
    const spec = inferChartSpec(res, null)!;
    const view = buildChartJsConfig({
      effectiveType: 'line', spec, rows: res.rows, palette: PALETTE,
      formatLocale: 'en-GB', isRtl: false, isNarrow: false, reducedMotion: false, totalLabel: 'Total', nullLabel: '(empty)'
    });
    expect(view.plottedCount).toBe(200);
    expect((view.data.datasets[0] as any).spanGaps).toBeFalse();
    // Latest point must be the last day (2025-01-01 + 219 days)
    expect(view.data.datasets[0].data[199]).toBe(220);
    expect(view.data.datasets[0].data[190]).toBeNull();
  });

  it('resolves nested CSS var(...) custom properties into Canvas-safe colors in readChartPalette()', () => {
    const rootStyle = document.documentElement.style;
    const prevTestSurface = rootStyle.getPropertyValue('--test-surface-probe');
    const prevNbSurface = rootStyle.getPropertyValue('--nb-surface');
    const prevNbMuted = rootStyle.getPropertyValue('--nb-muted');
    try {
      rootStyle.setProperty('--test-surface-probe', '#fafbfc');
      rootStyle.setProperty('--nb-surface', 'var(--test-surface-probe, #ffffff)');
      rootStyle.setProperty('--nb-muted', 'var(--missing-muted-probe, #64748b)');
      const resolved = readChartPalette();
      expect(resolved.surface).not.toContain('var(');
      expect(resolved.muted).not.toContain('var(');
      expect(resolved.surface).toBe('rgb(250, 251, 252)');
      expect(resolved.muted).toBe('rgb(100, 116, 139)');
    } finally {
      if (prevTestSurface) rootStyle.setProperty('--test-surface-probe', prevTestSurface);
      else rootStyle.removeProperty('--test-surface-probe');
      if (prevNbSurface) rootStyle.setProperty('--nb-surface', prevNbSurface);
      else rootStyle.removeProperty('--nb-surface');
      if (prevNbMuted) rootStyle.setProperty('--nb-muted', prevNbMuted);
      else rootStyle.removeProperty('--nb-muted');
    }
  });
});
