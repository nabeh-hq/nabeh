/**
 * Pure, framework-free models for deterministic, zero-LLM result charts.
 * Zero Angular or Chart.js imports allowed in this module.
 */

/** Single authoritative pattern for SQL aggregate function calls (shared across classifier and G3). */
export const SQL_AGGREGATE_CALL_RE =
  /^(count|sum|avg|average|min|max|median|stddev|variance)\s*\(/i;

export const ALL_MEASURES_VALUE = '__ALL__';

export type SqlAggFn =
  | 'SUM'
  | 'COUNT'
  | 'COUNT_DISTINCT'
  | 'AVG'
  | 'MIN'
  | 'MAX'
  | 'MEDIAN'
  | 'STDDEV'
  | 'VARIANCE';

export type ColumnRole =
  | 'temporal'
  | 'measure'
  | 'identifier'
  | 'category'
  | 'long_text'
  | 'empty';

export type TemporalGranularity =
  | 'year'
  | 'quarter'
  | 'month'         // YYYY-MM
  | 'month_of_year' // 1..12 or Jan..Dec / يناير..ديسمبر
  | 'week'          // YYYY-Www or YYYY-Ww
  | 'day'           // YYYY-MM-DD
  | 'datetime';     // ISO timestamp

export type UnitKind =
  | { kind: 'iso_currency'; code: string }
  | { kind: 'generic_currency' }
  | { kind: 'percent'; scale: '0_to_100' | '0_to_1' }
  | { kind: 'suffix'; label: string }
  | { kind: 'none' };

export interface ClassifiedColumn {
  name: string;
  label: string;
  typeName: string;
  role: ColumnRole;
  isAggregateCall: boolean;
  sqlAggFn: SqlAggFn | null;
  isAdditiveMeasure: boolean;
  temporalGranularity?: TemporalGranularity;
  unit: UnitKind;
  distinctCount: number;
  nonNullCount: number;
  maxLabelLength: number;
  minNumber?: number;
  maxNumber?: number;
  allIntegers?: boolean;
  hasNegative?: boolean;
}

export type ChartType =
  | 'bar'
  | 'horizontal-bar'
  | 'stacked-bar'
  | 'line'
  | 'area'
  | 'donut'
  | 'scatter';

export type PrimeChartType = 'bar' | 'line' | 'doughnut' | 'scatter';

export type ChartConfidence = 'high' | 'medium';

export type ChartNoticeCode =
  | 'PARTIAL_PAGINATED'
  | 'PARTIAL_WITH_TOTAL'
  | 'STORED_PREVIEW'
  | 'CATEGORY_CAPPED'
  | 'TIME_POINTS_CAPPED'
  | 'POINTS_CAPPED'
  | 'CHRONOLOGICAL_SORT';

export interface ChartNotice {
  code: ChartNoticeCode;
  params: Record<string, number | string>;
}

export interface ChartSpec {
  defaultType: ChartType;
  allowedTypes: ChartType[];
  confidence: ChartConfidence;
  autoActivate: boolean;

  dimensionCol: ClassifiedColumn | null;
  seriesPivotCol: ClassifiedColumn | null;
  candidateDimensions: ClassifiedColumn[];

  activeMeasures: ClassifiedColumn[];
  candidateMeasures: ClassifiedColumn[];
  scaleCompatibleAll: boolean;

  maxPlottedItems: number;
  chronologicallySorted: boolean;
  notices: ChartNotice[];
}

export interface ChartInferenceContext {
  fromHistory?: boolean;
  previewTruncated?: boolean;
  pinnedDimension?: string | null;
  pinnedMeasure?: string | null;
}

export interface SemanticIndex {
  unambiguousPkNames: Set<string>;
  tableColUnits: Map<string, string>;
  unambiguousColUnits: Map<string, string>;
}

/** Lightweight handle exposed by ResultChartComponent so parent never imports the class at runtime. */
export interface ChartExportHandle {
  exportPng(): void;
}
