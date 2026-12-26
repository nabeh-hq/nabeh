/**
 * Pure, schema-agnostic deterministic ChartSpec inferrer.
 * Zero Angular or Chart.js imports allowed.
 */

import { QueryResult, SanitizedSchemaResponse } from '../models/nabeh.models';
import {
  ALL_MEASURES_VALUE,
  ChartConfidence,
  ChartInferenceContext,
  ChartNotice,
  ChartSpec,
  ChartType,
  ClassifiedColumn,
  PrimeChartType,
  UnitKind
} from './chart.models';
import {
  buildSemanticIndex,
  classifyColumns,
  getRawCell,
  hasSqlAggregation,
  parseNumericValue,
  parseTemporalOrderKey
} from './column-classifier';

const NULL_SENTINEL = '\0NULL';
const MAX_VERTICAL_CATEGORIES = 20;
const MAX_HORIZONTAL_CATEGORIES = 25;
const MAX_TIME_POINTS = 200;
const MAX_SCATTER_POINTS = 200;
const MAX_PIVOT_SERIES = 6;
const MIN_PIVOT_SERIES = 2;
const MAX_R2_DIMENSIONS = 25;
const MAX_COMPATIBLE_MEASURES = 4;
const SCALE_COMPATIBILITY_RATIO = 10;

export function toPrimeChartType(type: ChartType): PrimeChartType {
  switch (type) {
    case 'line':
    case 'area':
      return 'line';
    case 'donut':
      return 'doughnut';
    case 'scatter':
      return 'scatter';
    case 'bar':
    case 'horizontal-bar':
    case 'stacked-bar':
    default:
      return 'bar';
  }
}

export function isUniqueKey(rows: Record<string, any>[], cols: ClassifiedColumn[]): boolean {
  const seen = new Set<string>();
  for (const row of rows) {
    const parts = cols.map(col => {
      const val = getRawCell(row, col.name);
      if (val === null || val === undefined || (typeof val === 'string' && val.trim() === '')) {
        return NULL_SENTINEL;
      }
      return String(val).trim();
    });
    const key = parts.join('\u0001');
    if (seen.has(key)) return false;
    seen.add(key);
  }
  return true;
}

function unitsCompatible(a: UnitKind, b: UnitKind): boolean {
  if (a.kind !== b.kind) return false;
  if (a.kind === 'iso_currency' && b.kind === 'iso_currency') return a.code === b.code;
  if (a.kind === 'percent' && b.kind === 'percent') return a.scale === b.scale;
  if (a.kind === 'suffix' && b.kind === 'suffix') return a.label.toLowerCase() === b.label.toLowerCase();
  return true;
}

function maxAbs(col: ClassifiedColumn): number {
  const minA = Math.abs(col.minNumber ?? 0);
  const maxA = Math.abs(col.maxNumber ?? 0);
  return Math.max(minA, maxA);
}

/**
 * Ranks measures purely by structural signals (zero domain word lists):
 * 1. Has explicit semantic unit
 * 2. sqlAggFn === 'SUM'
 * 3. Non-integer continuous measure
 * 4. Original SQL column order
 */
function rankMeasures(measures: ClassifiedColumn[]): ClassifiedColumn[] {
  return measures
    .map((col, idx) => ({ col, idx }))
    .sort((a, b) => {
      const aUnit = a.col.unit.kind !== 'none' ? 0 : 1;
      const bUnit = b.col.unit.kind !== 'none' ? 0 : 1;
      if (aUnit !== bUnit) return aUnit - bUnit;

      const aSum = a.col.sqlAggFn === 'SUM' ? 0 : 1;
      const bSum = b.col.sqlAggFn === 'SUM' ? 0 : 1;
      if (aSum !== bSum) return aSum - bSum;

      const aCont = a.col.allIntegers === false ? 0 : 1;
      const bCont = b.col.allIntegers === false ? 0 : 1;
      if (aCont !== bCont) return aCont - bCont;

      return a.idx - b.idx;
    })
    .map(entry => entry.col);
}

function areMeasuresScaleCompatible(measures: ClassifiedColumn[]): boolean {
  if (measures.length < 2 || measures.length > MAX_COMPATIBLE_MEASURES) {
    return false;
  }
  const refUnit = measures[0].unit;
  for (let i = 1; i < measures.length; i++) {
    if (!unitsCompatible(refUnit, measures[i].unit)) {
      return false;
    }
  }
  const magnitudes = measures.map(maxAbs).filter(v => v > 0);
  if (magnitudes.length === measures.length) {
    const minMag = Math.min(...magnitudes);
    const maxMag = Math.max(...magnitudes);
    if (maxMag / minMag > SCALE_COMPATIBILITY_RATIO) {
      return false;
    }
  }
  return true;
}

function countFiniteNumericValues(rows: Record<string, any>[], col: ClassifiedColumn): number {
  let count = 0;
  for (const row of rows) {
    if (parseNumericValue(getRawCell(row, col.name)) !== null) {
      count++;
    }
  }
  return count;
}

function measureSum(rows: Record<string, any>[], col: ClassifiedColumn): number {
  let sum = 0;
  for (const row of rows) {
    const n = parseNumericValue(getRawCell(row, col.name));
    if (n !== null) sum += n;
  }
  return sum;
}

function isMonotonicRanked(rows: Record<string, any>[], col: ClassifiedColumn): boolean {
  const nums: number[] = [];
  for (const row of rows) {
    const n = parseNumericValue(getRawCell(row, col.name));
    if (n !== null) nums.push(n);
  }
  if (nums.length < 2) return false;
  let nonIncreasing = true;
  let nonDecreasing = true;
  let hasStrict = false;
  for (let i = 1; i < nums.length; i++) {
    if (nums[i] > nums[i - 1]) nonIncreasing = false;
    if (nums[i] < nums[i - 1]) nonDecreasing = false;
    if (nums[i] !== nums[i - 1]) hasStrict = true;
  }
  return hasStrict && (nonIncreasing || nonDecreasing);
}

function isTemporalOrderUnsorted(
  rows: Record<string, any>[],
  timeCol: ClassifiedColumn
): boolean {
  const seen = new Set<string>();
  const orderKeys: number[] = [];
  for (const row of rows) {
    const raw = getRawCell(row, timeCol.name);
    const sentinel = raw === null || raw === undefined ? NULL_SENTINEL : String(raw).trim();
    if (seen.has(sentinel)) continue;
    seen.add(sentinel);
    const key = parseTemporalOrderKey(raw, timeCol.temporalGranularity);
    if (key === null) return false;
    orderKeys.push(key);
  }
  for (let i = 1; i < orderKeys.length; i++) {
    if (orderKeys[i] < orderKeys[i - 1]) return true;
  }
  return false;
}

function computePartialState(
  result: QueryResult,
  ctx?: ChartInferenceContext
): { isPartial: boolean; partialNotice: ChartNotice | null } {
  const offset = result.pagination?.offset ?? 0;
  const hasMore = Boolean(result.pagination?.hasMore);
  const total = result.totalRowCount ?? null;
  const explicitRowLimit = Boolean(result.pagination?.explicitRowLimit);
  const visibleCount = result.rows.length;

  const effectivePreviewTruncated =
    Boolean(ctx?.fromHistory && ctx?.previewTruncated) &&
    (total != null ? visibleCount < total : visibleCount < result.rowCount);

  const missingPrefix = offset > 0;
  const missingSuffix =
    hasMore || (total != null && total > offset + visibleCount && !explicitRowLimit);

  const isPartial = effectivePreviewTruncated || missingPrefix || missingSuffix;
  if (!isPartial) {
    return { isPartial: false, partialNotice: null };
  }

  // Active pagination takes precedence over static history preview
  if ((hasMore || missingPrefix) && total != null) {
    return {
      isPartial: true,
      partialNotice: {
        code: 'PARTIAL_WITH_TOTAL',
        params: { start: offset + 1, end: offset + visibleCount, total }
      }
    };
  }
  if (hasMore || missingPrefix) {
    return {
      isPartial: true,
      partialNotice: {
        code: 'PARTIAL_PAGINATED',
        params: { shown: visibleCount }
      }
    };
  }
  if (effectivePreviewTruncated) {
    return {
      isPartial: true,
      partialNotice: {
        code: 'STORED_PREVIEW',
        params: { shown: visibleCount, total: total ?? result.rowCount }
      }
    };
  }
  if (total != null) {
    return {
      isPartial: true,
      partialNotice: {
        code: 'PARTIAL_WITH_TOTAL',
        params: { start: offset + 1, end: offset + visibleCount, total }
      }
    };
  }
  return {
    isPartial: true,
    partialNotice: { code: 'PARTIAL_PAGINATED', params: { shown: visibleCount } }
  };
}

function computeUnplottedCols(
  classified: ClassifiedColumn[],
  dimensionCol: ClassifiedColumn | null,
  seriesPivotCol: ClassifiedColumn | null,
  candidateMeasures: ClassifiedColumn[]
): number {
  const accounted = new Set<string>();
  if (dimensionCol) accounted.add(dimensionCol.name);
  if (seriesPivotCol) accounted.add(seriesPivotCol.name);
  for (const m of candidateMeasures.slice(0, MAX_COMPATIBLE_MEASURES)) {
    accounted.add(m.name);
  }
  return classified.filter(c => c.role !== 'empty' && !accounted.has(c.name)).length;
}

function buildDonutAllowed(
  rows: Record<string, any>[],
  activeMeasures: ClassifiedColumn[]
): boolean {
  if (activeMeasures.length !== 1) return false;
  if (rows.length < 2 || rows.length > 7) return false;
  const m = activeMeasures[0];
  if (!m.isAdditiveMeasure || m.hasNegative) return false;
  return measureSum(rows, m) > 0;
}

function findR1bPivot(
  rows: Record<string, any>[],
  timeCol: ClassifiedColumn,
  categories: ClassifiedColumn[]
): ClassifiedColumn | null {
  for (const cat of categories) {
    if (cat.distinctCount >= MIN_PIVOT_SERIES && cat.distinctCount <= MAX_PIVOT_SERIES) {
      if (isUniqueKey(rows, [timeCol, cat])) {
        return cat;
      }
    }
  }
  return null;
}

function findR2Pair(
  rows: Record<string, any>[],
  categories: ClassifiedColumn[]
): { dim: ClassifiedColumn; pivot: ClassifiedColumn } | null {
  if (categories.length < 2) return null;
  for (let i = 0; i < categories.length; i++) {
    for (let j = i + 1; j < categories.length; j++) {
      const a = categories[i];
      const b = categories[j];
      if (!isUniqueKey(rows, [a, b])) continue;

      const aIsPivotCandidate =
        a.distinctCount >= MIN_PIVOT_SERIES &&
        a.distinctCount <= MAX_PIVOT_SERIES &&
        b.distinctCount >= 2 &&
        b.distinctCount <= MAX_R2_DIMENSIONS &&
        !isUniqueKey(rows, [b]);

      const bIsPivotCandidate =
        b.distinctCount >= MIN_PIVOT_SERIES &&
        b.distinctCount <= MAX_PIVOT_SERIES &&
        a.distinctCount >= 2 &&
        a.distinctCount <= MAX_R2_DIMENSIONS &&
        !isUniqueKey(rows, [a]);

      if (!aIsPivotCandidate && !bIsPivotCandidate) continue;

      if (aIsPivotCandidate && bIsPivotCandidate) {
        // Higher cardinality is primary dimension; tie-break keeps first SQL column as dimension
        return b.distinctCount > a.distinctCount
          ? { dim: b, pivot: a }
          : { dim: a, pivot: b };
      }
      return bIsPivotCandidate ? { dim: a, pivot: b } : { dim: b, pivot: a };
    }
  }
  return null;
}

export function inferChartSpec(
  result: QueryResult | null | undefined,
  schema: SanitizedSchemaResponse | null | undefined,
  ctx?: ChartInferenceContext
): ChartSpec | null {
  // G1 — Empty / scalar
  if (!result || !result.columns?.length || !result.rows || result.rows.length < 2) {
    return null;
  }

  const rows = result.rows;
  const semanticIndex = buildSemanticIndex(schema);
  const classified = classifyColumns(result.columns, rows, result.sql, semanticIndex);

  const temporals = classified.filter(c => c.role === 'temporal');
  const categories = classified.filter(c => c.role === 'category');
  const identifiers = classified.filter(c => c.role === 'identifier');
  const rawMeasures = classified.filter(c => c.role === 'measure');

  // G2 — No plottable measure (at least one measure with >= 2 finite numeric values)
  const plottableMeasures = rawMeasures.filter(m => countFiniteNumericValues(rows, m) >= 2);
  if (plottableMeasures.length === 0) {
    return null;
  }

  const aggregated = hasSqlAggregation(result.sql, classified);

  // G3 — Raw entity dump (outer aggregation check; catches both wide tables and 3-col timestamp listings)
  if (!aggregated && identifiers.length >= 1 && (classified.length >= 4 || temporals.length >= 1)) {
    return null;
  }

  // Post-classification sole-identifier promotion for aggregated queries (D5)
  if (
    aggregated &&
    temporals.length === 0 &&
    categories.length === 0 &&
    identifiers.length === 1 &&
    isUniqueKey(rows, [identifiers[0]])
  ) {
    const promoted = identifiers.pop()!;
    promoted.role = 'category';
    categories.push(promoted);
  }

  const candidateMeasures = rankMeasures(plottableMeasures);
  const { isPartial, partialNotice } = computePartialState(result, ctx);
  const explicitRowLimit = Boolean(result.pagination?.explicitRowLimit);

  const baseNotices: ChartNotice[] = partialNotice ? [partialNotice] : [];
  const scaleCompatibleAll = areMeasuresScaleCompatible(candidateMeasures);

  const selectMeasuresForWide = (): ClassifiedColumn[] => {
    const pinned = ctx?.pinnedMeasure;
    if (pinned && pinned !== ALL_MEASURES_VALUE) {
      const found = candidateMeasures.find(m => m.name === pinned);
      if (found) return [found];
    }
    if (scaleCompatibleAll) {
      return candidateMeasures.slice(0, MAX_COMPATIBLE_MEASURES);
    }
    return [candidateMeasures[0]];
  };

  const selectMeasureForPivoted = (): ClassifiedColumn => {
    const pinned = ctx?.pinnedMeasure;
    if (pinned && pinned !== ALL_MEASURES_VALUE) {
      const found = candidateMeasures.find(m => m.name === pinned);
      if (found) return found;
    }
    return candidateMeasures[0];
  };

  // Pre-compute legal candidateDimensions for Dimension picker
  const legalUniqueDims: ClassifiedColumn[] = [
    ...temporals.filter(t => isUniqueKey(rows, [t])),
    ...categories.filter(c => isUniqueKey(rows, [c]))
  ];

  // Helper runners for R1, R2, R3
  const buildR1a = (timeCol: ClassifiedColumn, candidateDims: ClassifiedColumn[]): ChartSpec => {
    const activeMeasures = selectMeasuresForWide();
    const notices = [...baseNotices];
    const sortedNeeded = isTemporalOrderUnsorted(rows, timeCol);
    if (sortedNeeded) {
      notices.push({ code: 'CHRONOLOGICAL_SORT', params: {} });
    }
    const uniquePoints = rows.length;
    if (uniquePoints > MAX_TIME_POINTS) {
      notices.push({
        code: 'TIME_POINTS_CAPPED',
        params: { shown: MAX_TIME_POINTS, total: uniquePoints }
      });
    }
    const defaultType: ChartType = uniquePoints >= 4 ? 'line' : 'bar';
    const allowArea = !(activeMeasures.length > 1 && activeMeasures.some(m => m.hasNegative));
    const allowedTypes: ChartType[] = allowArea ? ['line', 'area', 'bar'] : ['line', 'bar'];
    const unplottedCols = computeUnplottedCols(classified, timeCol, null, candidateMeasures);
    const confidence: ChartConfidence =
      unplottedCols === 0 && !isPartial && uniquePoints <= MAX_TIME_POINTS ? 'high' : 'medium';

    return {
      defaultType,
      allowedTypes,
      confidence,
      autoActivate: confidence === 'high' && !isPartial,
      dimensionCol: timeCol,
      seriesPivotCol: null,
      candidateDimensions: candidateDims,
      activeMeasures,
      candidateMeasures,
      scaleCompatibleAll,
      maxPlottedItems: MAX_TIME_POINTS,
      chronologicallySorted: sortedNeeded,
      notices
    };
  };

  const buildR1b = (
    timeCol: ClassifiedColumn,
    pivotCol: ClassifiedColumn
  ): ChartSpec => {
    const measure = selectMeasureForPivoted();
    const notices = [...baseNotices];
    const sortedNeeded = isTemporalOrderUnsorted(rows, timeCol);
    if (sortedNeeded) {
      notices.push({ code: 'CHRONOLOGICAL_SORT', params: {} });
    }
    const uniquePoints = timeCol.distinctCount;
    if (uniquePoints > MAX_TIME_POINTS) {
      notices.push({
        code: 'TIME_POINTS_CAPPED',
        params: { shown: MAX_TIME_POINTS, total: uniquePoints }
      });
    }
    const defaultType: ChartType = uniquePoints >= 4 ? 'line' : 'bar';
    const allowedTypes: ChartType[] = ['line', 'bar'];
    if (measure.isAdditiveMeasure && !measure.hasNegative) {
      allowedTypes.push('stacked-bar');
    }
    const unplottedCols = computeUnplottedCols(classified, timeCol, pivotCol, candidateMeasures);
    const confidence: ChartConfidence =
      unplottedCols === 0 && !isPartial && uniquePoints <= MAX_TIME_POINTS ? 'high' : 'medium';

    return {
      defaultType,
      allowedTypes,
      confidence,
      autoActivate: confidence === 'high' && !isPartial,
      dimensionCol: timeCol,
      seriesPivotCol: pivotCol,
      candidateDimensions: [timeCol],
      activeMeasures: [measure],
      candidateMeasures,
      scaleCompatibleAll: false,
      maxPlottedItems: MAX_TIME_POINTS,
      chronologicallySorted: sortedNeeded,
      notices
    };
  };

  const buildR2 = (dim: ClassifiedColumn, pivot: ClassifiedColumn): ChartSpec => {
    const measure = selectMeasureForPivoted();
    const notices = [...baseNotices];
    const defaultType: ChartType =
      dim.distinctCount > 8 || dim.maxLabelLength > 16 ? 'horizontal-bar' : 'bar';
    const allowedTypes: ChartType[] = ['bar', 'horizontal-bar'];
    if (measure.isAdditiveMeasure && !measure.hasNegative) {
      allowedTypes.push('stacked-bar');
    }
    const maxPlottedItems =
      defaultType === 'horizontal-bar' ? MAX_HORIZONTAL_CATEGORIES : MAX_VERTICAL_CATEGORIES;
    if (dim.distinctCount > maxPlottedItems) {
      notices.push({
        code: 'CATEGORY_CAPPED',
        params: { shown: maxPlottedItems, total: dim.distinctCount }
      });
    }
    const unplottedCols = computeUnplottedCols(classified, dim, pivot, candidateMeasures);
    const confidence: ChartConfidence =
      dim.distinctCount <= 15 && unplottedCols === 0 && !isPartial ? 'high' : 'medium';

    return {
      defaultType,
      allowedTypes,
      confidence,
      autoActivate: confidence === 'high' && !isPartial,
      dimensionCol: dim,
      seriesPivotCol: pivot,
      candidateDimensions: [dim],
      activeMeasures: [measure],
      candidateMeasures,
      scaleCompatibleAll: false,
      maxPlottedItems,
      chronologicallySorted: false,
      notices
    };
  };

  const buildR3 = (catCol: ClassifiedColumn, candidateDims: ClassifiedColumn[]): ChartSpec => {
    const activeMeasures = selectMeasuresForWide();
    const notices = [...baseNotices];
    const isRanked = isMonotonicRanked(rows, activeMeasures[0]);
    const defaultType: ChartType =
      rows.length > 8 || catCol.maxLabelLength > 16 || isRanked ? 'horizontal-bar' : 'bar';
    const allowedTypes: ChartType[] = ['bar', 'horizontal-bar'];
    if (buildDonutAllowed(rows, activeMeasures)) {
      allowedTypes.push('donut');
    }
    const maxPlottedItems =
      defaultType === 'horizontal-bar' ? MAX_HORIZONTAL_CATEGORIES : MAX_VERTICAL_CATEGORIES;
    if (rows.length > maxPlottedItems) {
      notices.push({
        code: 'CATEGORY_CAPPED',
        params: { shown: maxPlottedItems, total: rows.length }
      });
    }
    const unplottedCols = computeUnplottedCols(classified, catCol, null, candidateMeasures);
    const confidence: ChartConfidence =
      rows.length <= MAX_HORIZONTAL_CATEGORIES && unplottedCols === 0 && !isPartial
        ? 'high'
        : 'medium';

    return {
      defaultType,
      allowedTypes,
      confidence,
      autoActivate: confidence === 'high' && !isPartial,
      dimensionCol: catCol,
      seriesPivotCol: null,
      candidateDimensions: candidateDims,
      activeMeasures,
      candidateMeasures,
      scaleCompatibleAll,
      maxPlottedItems,
      chronologicallySorted: false,
      notices
    };
  };

  // Honor pinned dimension if still valid
  if (ctx?.pinnedDimension) {
    const pinnedUnique = legalUniqueDims.find(d => d.name === ctx.pinnedDimension);
    if (pinnedUnique) {
      return pinnedUnique.role === 'temporal'
        ? buildR1a(pinnedUnique, legalUniqueDims)
        : buildR3(pinnedUnique, legalUniqueDims);
    }
  }

  // R1 — Time Series (wide R1a first, then pivoted R1b)
  for (const t of temporals) {
    if (isUniqueKey(rows, [t])) {
      return buildR1a(t, legalUniqueDims);
    }
  }
  for (const t of temporals) {
    const pivot = findR1bPivot(rows, t, categories);
    if (pivot) {
      return buildR1b(t, pivot);
    }
  }

  // R2 — Grouped / Pivoted Category
  const r2Pair = findR2Pair(rows, categories);
  if (r2Pair) {
    return buildR2(r2Pair.dim, r2Pair.pivot);
  }

  // R3 — Category × Measure(s)
  for (const cat of categories) {
    if (isUniqueKey(rows, [cat])) {
      return buildR3(cat, legalUniqueDims);
    }
  }

  // Duplicate-Dimension Stop Gate (mandatory before R4/R5)
  if (temporals.length > 0 || categories.length > 0) {
    return null;
  }

  // R4 — Ranked Identifier × Measure
  if (
    identifiers.length === 1 &&
    isUniqueKey(rows, [identifiers[0]]) &&
    rows.length >= 2 &&
    rows.length <= MAX_HORIZONTAL_CATEGORIES
  ) {
    const idCol = identifiers[0];
    const activeMeasures = selectMeasuresForWide();
    const unplottedCols = computeUnplottedCols(classified, idCol, null, candidateMeasures);
    const confidence: ChartConfidence =
      explicitRowLimit && unplottedCols === 0 && !isPartial ? 'high' : 'medium';

    return {
      defaultType: 'horizontal-bar',
      allowedTypes: ['horizontal-bar', 'bar'],
      confidence,
      autoActivate: confidence === 'high' && !isPartial,
      dimensionCol: idCol,
      seriesPivotCol: null,
      candidateDimensions: [idCol],
      activeMeasures,
      candidateMeasures,
      scaleCompatibleAll,
      maxPlottedItems: MAX_HORIZONTAL_CATEGORIES,
      chronologicallySorted: false,
      notices: [...baseNotices]
    };
  }

  // R5 — Two-Measure Correlation (scatter)
  if (candidateMeasures.length >= 2 && rows.length >= 3) {
    const mX = candidateMeasures[0];
    const mY = candidateMeasures[1];
    const hasVariance =
      mX.minNumber !== undefined &&
      mX.maxNumber !== undefined &&
      mX.minNumber !== mX.maxNumber &&
      mY.minNumber !== undefined &&
      mY.maxNumber !== undefined &&
      mY.minNumber !== mY.maxNumber;

    if (hasVariance) {
      const notices = [...baseNotices];
      if (rows.length > MAX_SCATTER_POINTS) {
        notices.push({
          code: 'POINTS_CAPPED',
          params: { shown: MAX_SCATTER_POINTS, total: rows.length }
        });
      }
      return {
        defaultType: 'scatter',
        allowedTypes: ['scatter'],
        confidence: 'medium',
        autoActivate: false,
        dimensionCol: null,
        seriesPivotCol: null,
        candidateDimensions: [],
        activeMeasures: [mX, mY],
        candidateMeasures,
        scaleCompatibleAll: false,
        maxPlottedItems: MAX_SCATTER_POINTS,
        chronologicallySorted: false,
        notices
      };
    }
  }

  return null;
}
