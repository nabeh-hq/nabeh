/**
 * Pure, schema-agnostic column classifier, conservative SQL projection scanner,
 * and safe unit normalizer. Zero Angular or Chart.js imports allowed.
 */

import { ColumnMeta, SanitizedSchemaResponse } from '../models/nabeh.models';
import {
  ClassifiedColumn,
  ColumnRole,
  SemanticIndex,
  SQL_AGGREGATE_CALL_RE,
  SqlAggFn,
  TemporalGranularity,
  UnitKind
} from './chart.models';

export interface SqlSourceRef {
  tableAlias: string | null;
  colName: string;
}

export interface SqlProjectionInfo {
  sqlAggFn: SqlAggFn | null;
  sourceRef: SqlSourceRef | null;
  complex: boolean;
}

export interface SqlScanResult {
  projections: Map<string, SqlProjectionInfo>;
  tableAliases: Map<string, string>;
  cteNames: Set<string>;
}

const SAMPLE_LIMIT = 100;
const FULL_SCAN_LIMIT = 1000;

const SQL_TEMPORAL_TYPES = new Set([
  'date',
  'datetime',
  'datetime2',
  'smalldatetime',
  'datetimeoffset',
  'timestamp',
  'timestamptz',
  'timestamp with time zone',
  'timestamp without time zone',
  'year'
]);

const SQL_BOOLEAN_TYPES = new Set(['bool', 'boolean', 'bit', 'tinyint(1)']);

const SQL_STRING_TYPES = new Set([
  'varchar',
  'varchar2',
  'nvarchar',
  'nvarchar2',
  'char',
  'nchar',
  'bpchar',
  'character',
  'character varying',
  'text',
  'tinytext',
  'mediumtext',
  'longtext',
  'clob',
  'nclob',
  'enum'
]);

const SQL_NUMERIC_TYPES = new Set([
  'int',
  'int2',
  'int4',
  'int8',
  'integer',
  'bigint',
  'smallint',
  'tinyint',
  'mediumint',
  'decimal',
  'numeric',
  'number',
  'float',
  'float4',
  'float8',
  'double',
  'double precision',
  'real',
  'money',
  'smallmoney',
  'dec',
  'fixed'
]);

const AGG_FN_KEYWORD_RE = /\b(COUNT|SUM|AVG|AVERAGE|MIN|MAX|MEDIAN|STDDEV|VARIANCE)\s*\(/i;

const NARROW_NUMERIC_ID_RE =
  /(^id$|_id$|^id_|(^|_)(pk|fk|uuid|guid|ssn|iban|row_num|rownum)$)/i;

const NARROW_STRING_ID_RE =
  /(^id$|_id$|^id_|(^|_)(pk|fk|uuid|guid|ssn|iban|email|phone|mobile|tel)$)/i;

const YEAR_NAME_RE = /(^|_)(year|yr|fiscal_year|calendar_year|period_year)$|^(السنة|عام)$/i;
const MONTH_NAME_COL_RE = /(^|_)(month|month_num|month_number|month_no)$|^(الشهر)$/i;
const QUARTER_NAME_COL_RE = /(^|_)(quarter|qtr)$|^(الربع)$/i;

const COUNT_NAME_RE = /(^|_)(count|cnt)$|^num_/i;
const PERCENT_NAME_RE = /(^|_)(pct|percent|percentage|share)(_|$)|%/i;
const NON_ADDITIVE_FALLBACK_RE =
  /(^|_)(avg|average|mean|median|min|max|rate|ratio|pct|percent|percentage|score|rating|price|unit_price|stddev|variance)(_|$)/i;
const ADDITIVE_FALLBACK_RE =
  /(^|_)(sum|total|count|cnt|qty|quantity|volume)(_|$)/i;

const ISO_DATETIME_RE = /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/;
const ISO_DAY_RE = /^\d{4}-\d{2}-\d{2}$/;
const ISO_MONTH_RE = /^\d{4}-(0[1-9]|1[0-2])$/;
const ISO_QUARTER_RE = /^(\d{4}[- ]?Q[1-4]|Q[1-4][- ]?\d{4})$/i;
const ISO_WEEK_RE = /^\d{4}-W(0?[1-9]|[1-4]\d|5[0-3])$/i;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const URL_RE = /^https?:\/\//i;
const PHONE_RE = /^\+?\d[\d\s\-()]{6,}$/;
const STRICT_NUMBER_RE = /^-?\d+(\.\d+)?([eE][+-]?\d+)?$/;
const LEADING_ZERO_INT_RE = /^-?0\d+$/;

const MONTH_NAME_MAP: Record<string, number> = {
  jan: 1, january: 1, يناير: 1,
  feb: 2, february: 2, فبراير: 2,
  mar: 3, march: 3, مارس: 3,
  apr: 4, april: 4, أبريل: 4, ابريل: 4,
  may: 5, مايو: 5,
  jun: 6, june: 6, يونيو: 6,
  jul: 7, july: 7, يوليو: 7,
  aug: 8, august: 8, أغسطس: 8, اغسطس: 8,
  sep: 9, sept: 9, september: 9, سبتمبر: 9,
  oct: 10, october: 10, أكتوبر: 10, اكتوبر: 10,
  nov: 11, november: 11, نوفمبر: 11,
  dec: 12, december: 12, ديسمبر: 12
};

const NON_ALIAS_KEYWORDS = new Set([
  'end', 'null', 'true', 'false', 'asc', 'desc', 'distinct', 'all', 'case', 'when', 'then', 'else'
]);

const isoCurrencyCache = new Map<string, boolean>();

export function buildSemanticIndex(
  schema: SanitizedSchemaResponse | null | undefined
): SemanticIndex {
  const unambiguousPkNames = new Set<string>();
  const tableColUnits = new Map<string, string>();
  const unambiguousColUnits = new Map<string, string>();

  if (!schema?.tables?.length) {
    return { unambiguousPkNames, tableColUnits, unambiguousColUnits };
  }

  const pkPresence = new Map<string, { seen: boolean; allPk: boolean }>();
  const colUnits = new Map<string, Set<string>>();

  for (const table of schema.tables) {
    const tableKey = (table.name || '').toLowerCase();
    for (const col of table.columns || []) {
      const colKey = (col.name || '').toLowerCase();
      if (!colKey) continue;

      const prevPk = pkPresence.get(colKey);
      const isPk = col.pk === true;
      if (!prevPk) {
        pkPresence.set(colKey, { seen: true, allPk: isPk });
      } else {
        prevPk.allPk = prevPk.allPk && isPk;
      }

      const rawUnit = typeof col.unit === 'string' ? col.unit.trim() : '';
      if (rawUnit) {
        if (tableKey) {
          tableColUnits.set(`${tableKey}.${colKey}`, rawUnit);
        }
        let unitSet = colUnits.get(colKey);
        if (!unitSet) {
          unitSet = new Set<string>();
          colUnits.set(colKey, unitSet);
        }
        unitSet.add(rawUnit);
      }
    }
  }

  for (const [colKey, state] of pkPresence.entries()) {
    if (state.seen && state.allPk) {
      unambiguousPkNames.add(colKey);
    }
  }

  for (const [colKey, unitSet] of colUnits.entries()) {
    if (unitSet.size === 1) {
      const [onlyUnit] = unitSet;
      unambiguousColUnits.set(colKey, onlyUnit);
    }
  }

  return { unambiguousPkNames, tableColUnits, unambiguousColUnits };
}

/** Reads a cell value using the same case-fallback convention as DataTableComponent. */
export function getRawCell(row: Record<string, any>, colName: string): unknown {
  return row[colName] !== undefined ? row[colName] : row[colName.toUpperCase()];
}

export function parseNumericValue(value: unknown): number | null {
  if (typeof value === 'number') {
    return Number.isFinite(value) ? value : null;
  }
  if (typeof value !== 'string') {
    return null;
  }
  const trimmed = value.trim();
  if (!trimmed) return null;
  if (trimmed.startsWith('+')) return null;
  if (LEADING_ZERO_INT_RE.test(trimmed)) return null;
  if (!STRICT_NUMBER_RE.test(trimmed)) return null;
  const num = Number(trimmed);
  return Number.isFinite(num) ? num : null;
}

/**
 * Strips SQL string literals ('...' with escaped '') and line/block comments
 * so keywords inside literals or comments never trigger false matches.
 */
export function sanitizeSql(sql: string | null | undefined): string {
  if (!sql) return '';
  let out = '';
  let i = 0;
  const len = sql.length;

  while (i < len) {
    const ch = sql[i];
    const next = i + 1 < len ? sql[i + 1] : '';

    // Line comment: -- ...
    if (ch === '-' && next === '-') {
      i += 2;
      while (i < len && sql[i] !== '\n') i++;
      out += ' ';
      continue;
    }

    // Block comment: /* ... */
    if (ch === '/' && next === '*') {
      i += 2;
      while (i < len && !(sql[i] === '*' && i + 1 < len && sql[i + 1] === '/')) {
        i++;
      }
      i += 2;
      out += ' ';
      continue;
    }

    // Single-quoted string literal: '...' (handling doubled '')
    if (ch === "'") {
      i++;
      while (i < len) {
        if (sql[i] === "'") {
          if (i + 1 < len && sql[i + 1] === "'") {
            i += 2;
            continue;
          }
          i++;
          break;
        }
        i++;
      }
      out += ' ';
      continue;
    }

    out += ch;
    i++;
  }

  return out;
}

function stripIdentQuotes(ident: string): string {
  const t = ident.trim();
  if (t.length >= 2) {
    if (
      (t.startsWith('"') && t.endsWith('"')) ||
      (t.startsWith('`') && t.endsWith('`')) ||
      (t.startsWith('[') && t.endsWith(']'))
    ) {
      return t.slice(1, -1).trim();
    }
  }
  return t;
}

function isWordBoundary(sql: string, start: number, end: number): boolean {
  const before = start > 0 ? sql[start - 1] : '';
  const after = end < sql.length ? sql[end] : '';
  const isWord = (c: string) => /[a-zA-Z0-9_$]/.test(c);
  return !isWord(before) && !isWord(after);
}

interface OuterSelectSlice {
  selectStart: number;
  selectBodyStart: number;
  selectBodyEnd: number;
  fromEnd: number;
  hasSetOperator: boolean;
  cteNames: Set<string>;
}

function findOuterSelectSlice(sanitizedSql: string): OuterSelectSlice | null {
  if (!sanitizedSql || !sanitizedSql.trim()) return null;

  let depth = 0;
  let outerSelectStart = -1;
  let outerFromStart = -1;
  let hasSetOperator = false;
  const cteNames = new Set<string>();

  const upper = sanitizedSql.toUpperCase();
  const len = sanitizedSql.length;

  // Detect CTE names in leading WITH clause (depth 0)
  let i = 0;
  while (i < len && /\s/.test(sanitizedSql[i])) i++;
  const startsWithWith =
    upper.startsWith('WITH', i) && isWordBoundary(upper, i, i + 4);

  if (startsWithWith) {
    let j = i + 4;
    while (j < len && /\s/.test(sanitizedSql[j])) j++;
    if (upper.startsWith('RECURSIVE', j) && isWordBoundary(upper, j, j + 9)) {
      j += 9;
    }
    let cteDepth = 0;
    while (j < len) {
      const ch = sanitizedSql[j];
      if (ch === '(') {
        cteDepth++;
        j++;
        continue;
      }
      if (ch === ')') {
        cteDepth = Math.max(0, cteDepth - 1);
        j++;
        continue;
      }
      if (cteDepth === 0) {
        if (upper.startsWith('SELECT', j) && isWordBoundary(upper, j, j + 6)) {
          i = j;
          break;
        }
        const m = sanitizedSql.slice(j).match(/^([`"\[]?[a-zA-Z_][\w$]*[`"\]]?)\s+(?:AS\b|\()/i);
        if (m) {
          const name = stripIdentQuotes(m[1]).toLowerCase();
          if (name && name !== 'select') {
            cteNames.add(name);
          }
          j += m[0].length - (m[0].endsWith('(') ? 1 : 0);
          continue;
        }
      }
      j++;
    }
  }

  for (let p = i; p < len; p++) {
    const ch = sanitizedSql[p];
    if (ch === '(') {
      depth++;
      continue;
    }
    if (ch === ')') {
      depth = Math.max(0, depth - 1);
      continue;
    }
    if (depth !== 0) continue;

    if (
      outerSelectStart < 0 &&
      upper.startsWith('SELECT', p) &&
      isWordBoundary(upper, p, p + 6)
    ) {
      outerSelectStart = p;
      p += 5;
      continue;
    }
    if (
      outerSelectStart >= 0 &&
      outerFromStart < 0 &&
      upper.startsWith('FROM', p) &&
      isWordBoundary(upper, p, p + 4)
    ) {
      outerFromStart = p;
      p += 3;
      continue;
    }
    if (
      (upper.startsWith('UNION', p) && isWordBoundary(upper, p, p + 5)) ||
      (upper.startsWith('INTERSECT', p) && isWordBoundary(upper, p, p + 9)) ||
      (upper.startsWith('EXCEPT', p) && isWordBoundary(upper, p, p + 6))
    ) {
      hasSetOperator = true;
    }
  }

  if (outerSelectStart < 0) return null;

  let selectBodyStart = outerSelectStart + 6;
  const afterSelect = sanitizedSql.slice(selectBodyStart);
  const modifierMatch = afterSelect.match(
    /^\s+(?:DISTINCT|ALL)\b|^\s+TOP\s+(?:\(\s*\d+\s*\)|\d+)\s*(?:PERCENT\b)?/i
  );
  if (modifierMatch) {
    selectBodyStart += modifierMatch[0].length;
    const secondMod = sanitizedSql
      .slice(selectBodyStart)
      .match(/^\s+(?:DISTINCT|ALL)\b|^\s+TOP\s+(?:\(\s*\d+\s*\)|\d+)\s*(?:PERCENT\b)?/i);
    if (secondMod) {
      selectBodyStart += secondMod[0].length;
    }
  }

  let selectBodyEnd = outerFromStart >= 0 ? outerFromStart : len;
  if (outerFromStart < 0) {
    const semi = sanitizedSql.indexOf(';', selectBodyStart);
    if (semi >= 0) selectBodyEnd = semi;
  }

  return {
    selectStart: outerSelectStart,
    selectBodyStart,
    selectBodyEnd,
    fromEnd: outerFromStart >= 0 ? outerFromStart + 4 : len,
    hasSetOperator,
    cteNames
  };
}

function splitTopLevelCommas(text: string): string[] {
  const parts: string[] = [];
  let depth = 0;
  let start = 0;

  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (ch === '(') depth++;
    else if (ch === ')') depth = Math.max(0, depth - 1);
    else if (ch === ',' && depth === 0) {
      parts.push(text.slice(start, i));
      start = i + 1;
    }
  }
  parts.push(text.slice(start));
  return parts;
}

function findMatchingParen(text: string, openIdx: number): number {
  let depth = 0;
  for (let i = openIdx; i < text.length; i++) {
    if (text[i] === '(') depth++;
    else if (text[i] === ')') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

function normalizeAggFn(raw: string, hasDistinct: boolean): SqlAggFn {
  const upper = raw.toUpperCase();
  if (upper === 'COUNT') return hasDistinct ? 'COUNT_DISTINCT' : 'COUNT';
  if (upper === 'AVERAGE') return 'AVG';
  if (
    upper === 'SUM' ||
    upper === 'AVG' ||
    upper === 'MIN' ||
    upper === 'MAX' ||
    upper === 'MEDIAN' ||
    upper === 'STDDEV' ||
    upper === 'VARIANCE'
  ) {
    return upper;
  }
  return 'SUM';
}

function extractAggFnFromCallLabel(label: string): SqlAggFn | null {
  const trimmed = label.trim();
  const match = trimmed.match(/^(COUNT|SUM|AVG|AVERAGE|MIN|MAX|MEDIAN|STDDEV|VARIANCE)\s*\(([\s\S]*)\)$/i);
  if (!match) return null;
  const fn = match[1];
  const inner = match[2].trim();
  const hasDistinct = /^DISTINCT\b/i.test(inner);
  return normalizeAggFn(fn, hasDistinct);
}

/**
 * Checks whether the OUTER query performs SQL aggregation or grouping.
 * Deliberately ignores aggregate calls inside WHERE/JOIN/scalar subqueries
 * and excludes window functions (AGG(...) OVER (...)).
 */
export function hasSqlAggregation(
  sql: string | null | undefined,
  columns: Pick<ClassifiedColumn, 'isAggregateCall'>[]
): boolean {
  if (columns.some(c => c.isAggregateCall)) {
    return true;
  }
  const sanitized = sanitizeSql(sql);
  if (!sanitized.trim()) {
    return false;
  }

  // 1. Check outer query (paren-depth 0) for GROUP BY
  let depth = 0;
  const upper = sanitized.toUpperCase();
  for (let i = 0; i < sanitized.length; i++) {
    const ch = sanitized[i];
    if (ch === '(') {
      depth++;
      continue;
    }
    if (ch === ')') {
      depth = Math.max(0, depth - 1);
      continue;
    }
    if (depth !== 0) continue;
    if (upper.startsWith('GROUP', i) && isWordBoundary(upper, i, i + 5)) {
      const rest = sanitized.slice(i + 5);
      if (/^\s+BY\b/i.test(rest)) {
        return true;
      }
    }
  }

  // 2. Check outermost SELECT ... FROM projection list for non-window aggregate calls at depth 0
  const slice = findOuterSelectSlice(sanitized);
  if (!slice || slice.hasSetOperator) {
    return false;
  }

  const projText = sanitized.slice(slice.selectBodyStart, slice.selectBodyEnd);
  const items = splitTopLevelCommas(projText);
  for (const rawItem of items) {
    const item = rawItem.trim();
    if (!item) continue;

    let itemDepth = 0;
    for (let i = 0; i < item.length; i++) {
      const ch = item[i];
      if (ch === '(') {
        itemDepth++;
        continue;
      }
      if (ch === ')') {
        itemDepth = Math.max(0, itemDepth - 1);
        continue;
      }
      if (itemDepth !== 0) continue;

      const sub = item.slice(i);
      const m = sub.match(AGG_FN_KEYWORD_RE);
      if (m && m.index === 0 && (i === 0 || !/[a-zA-Z0-9_$]/.test(item[i - 1]))) {
        const openIdx = i + m[0].length - 1;
        const closeIdx = findMatchingParen(item, openIdx);
        if (closeIdx > openIdx) {
          const afterClose = item.slice(closeIdx + 1);
          if (!/^\s*OVER\s*\(/i.test(afterClose)) {
            return true;
          }
          i = closeIdx;
        }
      }
    }
  }

  return false;
}

function parseFromAliases(sanitizedSql: string, fromEnd: number): Map<string, string> {
  const aliases = new Map<string, string>();
  if (fromEnd >= sanitizedSql.length) return aliases;

  let depth = 0;
  let end = sanitizedSql.length;
  const upper = sanitizedSql.toUpperCase();

  for (let i = fromEnd; i < sanitizedSql.length; i++) {
    const ch = sanitizedSql[i];
    if (ch === '(') {
      depth++;
      continue;
    }
    if (ch === ')') {
      depth = Math.max(0, depth - 1);
      continue;
    }
    if (depth !== 0) continue;
    if (ch === ';') {
      end = i;
      break;
    }
    const stopKeywords = ['WHERE', 'GROUP', 'HAVING', 'ORDER', 'LIMIT', 'OFFSET', 'FETCH', 'UNION', 'INTERSECT', 'EXCEPT'];
    let hitStop = false;
    for (const kw of stopKeywords) {
      if (upper.startsWith(kw, i) && isWordBoundary(upper, i, i + kw.length)) {
        end = i;
        hitStop = true;
        break;
      }
    }
    if (hitStop) break;
  }

  const fromClause = sanitizedSql.slice(fromEnd, end);
  // Match table names and optional aliases immediately after start (FROM) or JOIN
  const tableRefRe =
    /(?:^|\bJOIN|,)\s*([`"\[]?[a-zA-Z_][\w$]*[`"\]]?(?:\s*\.\s*[`"\[]?[a-zA-Z_][\w$]*[`"\]]?)?)(?:\s+(?:AS\s+)?([`"\[]?[a-zA-Z_][\w$]*[`"\]]?))?/gi;

  let match: RegExpExecArray | null;
  while ((match = tableRefRe.exec(fromClause)) !== null) {
    const fullTable = match[1].replace(/\s+/g, '');
    const parts = fullTable.split('.');
    const tableName = stripIdentQuotes(parts[parts.length - 1]).toLowerCase();
    if (!tableName || NON_ALIAS_KEYWORDS.has(tableName)) continue;
    aliases.set(tableName, tableName);

    const rawAlias = match[2];
    if (rawAlias) {
      const alias = stripIdentQuotes(rawAlias).toLowerCase();
      const aliasSkip = new Set(['on', 'using', 'inner', 'left', 'right', 'full', 'outer', 'cross', 'join', 'natural', 'where', 'group', 'order', 'having', 'limit', 'set']);
      if (alias && !aliasSkip.has(alias)) {
        aliases.set(alias, tableName);
      }
    }
  }

  return aliases;
}

function splitExpressionAndAlias(item: string): { expr: string; alias: string | null } {
  const trimmed = item.trim();
  if (!trimmed) return { expr: '', alias: null };

  // Explicit AS <alias> at depth 0
  let depth = 0;
  let lastAsIdx = -1;
  const upper = trimmed.toUpperCase();
  for (let i = 0; i < trimmed.length; i++) {
    const ch = trimmed[i];
    if (ch === '(') depth++;
    else if (ch === ')') depth = Math.max(0, depth - 1);
    else if (depth === 0 && upper.startsWith('AS', i) && isWordBoundary(upper, i, i + 2)) {
      lastAsIdx = i;
    }
  }

  if (lastAsIdx > 0) {
    const aliasCandidate = trimmed.slice(lastAsIdx + 2).trim();
    // Check for explicit AS <alias> at depth 0
    if (/^[`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?$/.test(aliasCandidate)) {
      return {
        expr: trimmed.slice(0, lastAsIdx).trim(),
        alias: stripIdentQuotes(aliasCandidate).toLowerCase()
      };
    }
  }

  // Implicit alias: trailing identifier separated by whitespace after ')' or ident token
  const implicitMatch = trimmed.match(/^(.*[\w\u0600-\u06FF\])"`])\s+([`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?)$/);
  if (implicitMatch) {
    const left = implicitMatch[1].trim();
    const right = stripIdentQuotes(implicitMatch[2]);
    // Make sure we don't split inside "DISTINCT col" or "SUM(a) OVER" or "a.b"
    const leftEndsWithModifier = /\b(DISTINCT|ALL|AND|OR|AS|CASE|WHEN|THEN|ELSE|END|NOT|IN|IS|LIKE|BETWEEN|CAST)$/i.test(left);
    const hasTopLevelParens = left.includes('(') && left.endsWith(')');
    const leftIsBareRef = /^[`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?(?:\.[`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?)?$/.test(left);
    if (!leftEndsWithModifier && !NON_ALIAS_KEYWORDS.has(right.toLowerCase()) && (hasTopLevelParens || leftIsBareRef)) {
      return { expr: left, alias: right.toLowerCase() };
    }
  }

  return { expr: trimmed, alias: null };
}

/**
 * Conservatively parses the outermost SELECT projection list.
 * Bails cleanly (empty map) on empty SQL or top-level UNION/INTERSECT/EXCEPT.
 */
export function extractSqlProjections(sanitizedSql: string): SqlScanResult {
  const projections = new Map<string, SqlProjectionInfo>();
  const emptyResult: SqlScanResult = {
    projections,
    tableAliases: new Map<string, string>(),
    cteNames: new Set<string>()
  };

  const slice = findOuterSelectSlice(sanitizedSql);
  if (!slice || slice.hasSetOperator) {
    return emptyResult;
  }

  const tableAliases = parseFromAliases(sanitizedSql, slice.fromEnd);
  const projText = sanitizedSql.slice(slice.selectBodyStart, slice.selectBodyEnd);
  const items = splitTopLevelCommas(projText);

  const simpleExprRe =
    /^(?:(SUM|COUNT|AVG|AVERAGE|MIN|MAX|MEDIAN|STDDEV|VARIANCE)\s*\(\s*(DISTINCT\s+)?(?:([`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?)\.)?([`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?)\s*\)|(?:([`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?)\.)?([`"\[]?[a-zA-Z_\u0600-\u06FF][\w$\u0600-\u06FF]*[`"\]]?))$/i;

  for (const rawItem of items) {
    const trimmed = rawItem.trim();
    if (!trimmed || trimmed === '*' || /\.\*$/.test(trimmed)) continue;

    const { expr, alias } = splitExpressionAndAlias(trimmed);
    if (!expr) continue;

    const exprKey = expr.replace(/\s+/g, '').toLowerCase();
    const record = (info: SqlProjectionInfo, fallbackKey?: string) => {
      if (alias) {
        projections.set(alias, info);
      } else if (fallbackKey) {
        projections.set(fallbackKey, info);
      } else {
        projections.set(exprKey, info);
      }
    };

    // COUNT(*)
    if (/^COUNT\s*\(\s*\*\s*\)$/i.test(expr)) {
      record({ sqlAggFn: 'COUNT', sourceRef: null, complex: false });
      continue;
    }

    // COUNT(DISTINCT ...) including multi-column or expression forms
    if (/^COUNT\s*\(\s*DISTINCT\b[\s\S]*\)$/i.test(expr) && !/\bOVER\s*\(/i.test(expr)) {
      record({ sqlAggFn: 'COUNT_DISTINCT', sourceRef: null, complex: false });
      continue;
    }

    // Reject complex / ambiguous expressions immediately (do not treat '*' inside COUNT(*) — handled above)
    if (
      /\b(CASE|OVER|SELECT)\b/i.test(expr) ||
      /[+\-*/%]/.test(expr)
    ) {
      record({ sqlAggFn: null, sourceRef: null, complex: true });
      continue;
    }

    const match = expr.match(simpleExprRe);
    if (!match) {
      record({ sqlAggFn: null, sourceRef: null, complex: true });
      continue;
    }

    if (match[1]) {
      const fn = normalizeAggFn(match[1], Boolean(match[2]));
      const tableAlias = match[3] ? stripIdentQuotes(match[3]).toLowerCase() : null;
      const colName = stripIdentQuotes(match[4]).toLowerCase();
      record({
        sqlAggFn: fn,
        sourceRef: { tableAlias, colName },
        complex: false
      });
    } else {
      const tableAlias = match[5] ? stripIdentQuotes(match[5]).toLowerCase() : null;
      const colName = stripIdentQuotes(match[6]).toLowerCase();
      record(
        {
          sqlAggFn: null,
          sourceRef: { tableAlias, colName },
          complex: false
        },
        colName
      );
    }
  }

  return { projections, tableAliases, cteNames: slice.cteNames };
}

function lookupProjection(
  scan: SqlScanResult,
  colName: string
): SqlProjectionInfo | null {
  const lower = colName.trim().toLowerCase();
  const direct = scan.projections.get(lower);
  if (direct) return direct;
  const compact = lower.replace(/\s+/g, '');
  return scan.projections.get(compact) ?? null;
}

function normalizeSqlType(typeName: string | undefined): string {
  if (!typeName) return '';
  return typeName
    .toLowerCase()
    .replace(/\bunsigned\b/g, '')
    .replace(/\([^)]*\)/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function isIsoCurrency(code: string): boolean {
  const upper = code.toUpperCase();
  const cached = isoCurrencyCache.get(upper);
  if (cached !== undefined) return cached;
  try {
    new Intl.NumberFormat('en', { style: 'currency', currency: upper });
    isoCurrencyCache.set(upper, true);
    return true;
  } catch {
    isoCurrencyCache.set(upper, false);
    return false;
  }
}

function normalizeRawUnit(
  rawUnit: string,
  minNumber?: number,
  maxNumber?: number,
  allIntegers?: boolean
): UnitKind {
  const trimmed = rawUnit.trim();
  if (!trimmed) return { kind: 'none' };

  const lower = trimmed.toLowerCase();
  if (lower === '%' || lower === 'percent' || lower === 'pct') {
    const isZeroToOne =
      minNumber !== undefined &&
      maxNumber !== undefined &&
      minNumber >= 0 &&
      maxNumber > 0 &&
      maxNumber <= 1 &&
      !allIntegers;
    return { kind: 'percent', scale: isZeroToOne ? '0_to_1' : '0_to_100' };
  }

  if (lower === 'currency' || lower === 'money' || lower === 'monetary') {
    return { kind: 'generic_currency' };
  }

  if (/^[A-Za-z]{3}$/.test(trimmed) && isIsoCurrency(trimmed)) {
    return { kind: 'iso_currency', code: trimmed.toUpperCase() };
  }

  return { kind: 'suffix', label: trimmed };
}

function resolveMeasureUnit(
  colName: string,
  sqlAggFn: SqlAggFn | null,
  projection: SqlProjectionInfo | null,
  scan: SqlScanResult,
  semanticIndex: SemanticIndex,
  minNumber?: number,
  maxNumber?: number,
  allIntegers?: boolean
): UnitKind {
  // COUNT / COUNT_DISTINCT are dimensionless; never inherit unit from COUNT(total_amount)
  if (sqlAggFn === 'COUNT' || sqlAggFn === 'COUNT_DISTINCT') {
    return { kind: 'none' };
  }

  const isComplex = projection?.complex === true;

  // Step A: projection sourceRef lookup
  if (!isComplex && projection?.sourceRef) {
    const { tableAlias, colName: refCol } = projection.sourceRef;
    let rawUnit: string | undefined;
    if (tableAlias) {
      const resolvedTable = scan.tableAliases.get(tableAlias) ?? tableAlias;
      if (!scan.cteNames.has(resolvedTable)) {
        rawUnit = semanticIndex.tableColUnits.get(`${resolvedTable}.${refCol}`);
      }
    }
    if (!rawUnit && !tableAlias) {
      rawUnit = semanticIndex.unambiguousColUnits.get(refCol);
    } else if (!rawUnit && tableAlias) {
      const resolvedTable = scan.tableAliases.get(tableAlias) ?? tableAlias;
      if (!scan.cteNames.has(resolvedTable)) {
        rawUnit = semanticIndex.unambiguousColUnits.get(refCol);
      }
    }
    if (rawUnit) {
      return normalizeRawUnit(rawUnit, minNumber, maxNumber, allIntegers);
    }
  }

  const isCountName = COUNT_NAME_RE.test(colName);

  // Step B: exact column name match
  if (!isComplex && !isCountName) {
    const exact = semanticIndex.unambiguousColUnits.get(colName.toLowerCase());
    if (exact) {
      return normalizeRawUnit(exact, minNumber, maxNumber, allIntegers);
    }
  }

  // Step C: unambiguous token match (skipped for count names and complex expressions)
  if (!isComplex && !isCountName) {
    const clean = colName.replace(/[^a-zA-Z0-9_]/g, ' ').trim();
    const matchedUnits = new Set<string>();
    for (const token of clean.split(/[_\s]+/)) {
      if (!token || token.length < 2) continue;
      const u = semanticIndex.unambiguousColUnits.get(token.toLowerCase());
      if (u) matchedUnits.add(u);
    }
    if (matchedUnits.size === 1) {
      const [onlyUnit] = matchedUnits;
      return normalizeRawUnit(onlyUnit, minNumber, maxNumber, allIntegers);
    }
  }

  // Step D: strict percent heuristic fallback (excludes bare "rate")
  if (PERCENT_NAME_RE.test(colName) && minNumber !== undefined && maxNumber !== undefined) {
    if (minNumber >= 0 && maxNumber > 0 && maxNumber <= 1 && !allIntegers) {
      return { kind: 'percent', scale: '0_to_1' };
    }
    if (minNumber >= 0 && maxNumber <= 100) {
      return { kind: 'percent', scale: '0_to_100' };
    }
  }

  return { kind: 'none' };
}

function computeIsAdditive(
  colName: string,
  sqlAggFn: SqlAggFn | null,
  unit: UnitKind
): boolean {
  // Rule 1: percentages are never additive
  if (unit.kind === 'percent') return false;

  // Rule 2: authoritative SQL aggregate function (domain- & language-agnostic)
  if (sqlAggFn === 'SUM' || sqlAggFn === 'COUNT') return true;
  if (sqlAggFn !== null) return false;

  // Rule 3: generic fallback ONLY when sqlAggFn is null
  if (NON_ADDITIVE_FALLBACK_RE.test(colName)) return false;
  return ADDITIVE_FALLBACK_RE.test(colName);
}

function detectTemporalFromStrings(values: string[]): TemporalGranularity | null {
  if (!values.length) return null;
  const total = values.length;

  const patterns: [RegExp, TemporalGranularity][] = [
    [ISO_DATETIME_RE, 'datetime'],
    [ISO_DAY_RE, 'day'],
    [ISO_MONTH_RE, 'month'],
    [ISO_QUARTER_RE, 'quarter'],
    [ISO_WEEK_RE, 'week']
  ];

  for (const [re, gran] of patterns) {
    let matched = 0;
    for (const v of values) {
      if (re.test(v)) matched++;
    }
    if (matched / total >= 0.8) {
      return gran;
    }
  }

  // Month-name probe (>= 90% canonical English or Arabic month names)
  let monthHits = 0;
  for (const v of values) {
    if (MONTH_NAME_MAP[v.toLowerCase()] !== undefined) {
      monthHits++;
    }
  }
  if (monthHits / total >= 0.9) {
    return 'month_of_year';
  }

  return null;
}

function detectTemporalFromCalendarInts(
  colName: string,
  numbers: number[]
): TemporalGranularity | null {
  if (!numbers.length) return null;
  const total = numbers.length;

  if (YEAR_NAME_RE.test(colName)) {
    const valid = numbers.filter(n => Number.isInteger(n) && n >= 1900 && n <= 2199).length;
    if (valid / total >= 0.9) return 'year';
  }
  if (MONTH_NAME_COL_RE.test(colName)) {
    const valid = numbers.filter(n => Number.isInteger(n) && n >= 1 && n <= 12).length;
    if (valid / total >= 0.9) return 'month_of_year';
  }
  if (QUARTER_NAME_COL_RE.test(colName)) {
    const valid = numbers.filter(n => Number.isInteger(n) && n >= 1 && n <= 4).length;
    if (valid / total >= 0.9) return 'quarter';
  }

  return null;
}

/** Parses a temporal cell value into a comparable numeric sort key (ascending chronological). */
export function parseTemporalOrderKey(
  value: unknown,
  granularity?: TemporalGranularity
): number | null {
  if (value === null || value === undefined) return null;
  const raw = String(value).trim();
  if (!raw) return null;

  if (granularity === 'year') {
    const n = Number(raw);
    return Number.isFinite(n) ? n : null;
  }

  if (granularity === 'month_of_year') {
    const asNum = Number(raw);
    if (Number.isInteger(asNum) && asNum >= 1 && asNum <= 12) return asNum;
    const mapped = MONTH_NAME_MAP[raw.toLowerCase()];
    return mapped ?? null;
  }

  if (granularity === 'quarter') {
    const intQ = Number(raw);
    if (Number.isInteger(intQ) && intQ >= 1 && intQ <= 4) return intQ;
    const m1 = raw.match(/^(\d{4})[- ]?Q([1-4])$/i);
    if (m1) return Number(m1[1]) * 10 + Number(m1[2]);
    const m2 = raw.match(/^Q([1-4])[- ]?(\d{4})$/i);
    if (m2) return Number(m2[2]) * 10 + Number(m2[1]);
    return null;
  }

  if (granularity === 'week') {
    const mw = raw.match(/^(\d{4})-W(0?[1-9]|[1-4]\d|5[0-3])$/i);
    if (mw) return Number(mw[1]) * 100 + Number(mw[2]);
    return null;
  }

  if (granularity === 'month') {
    const mm = raw.match(/^(\d{4})-(0[1-9]|1[0-2])$/);
    if (mm) return Number(mm[1]) * 100 + Number(mm[2]);
    return null;
  }

  // day / datetime: parse via Date.UTC fallback
  const normalized = raw.includes(' ') && !raw.includes('T') ? raw.replace(' ', 'T') : raw;
  const ms = Date.parse(normalized);
  return Number.isFinite(ms) ? ms : null;
}

function medianLength(lengths: number[]): number {
  if (!lengths.length) return 0;
  const sorted = [...lengths].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 === 0 ? (sorted[mid - 1] + sorted[mid]) / 2 : sorted[mid];
}

export function classifyColumns(
  columns: ColumnMeta[],
  rows: Record<string, any>[],
  sql: string | null | undefined,
  semanticIndex: SemanticIndex
): ClassifiedColumn[] {
  const sanitized = sanitizeSql(sql);
  const scan = extractSqlProjections(sanitized);
  const scanLimit = Math.min(rows.length, FULL_SCAN_LIMIT);
  const sampleLimit = Math.min(rows.length, SAMPLE_LIMIT);

  return columns.map(col => {
    const name = col.name;
    const rawType = col.typeName || '';
    const normType = normalizeSqlType(rawType);
    const isTinyInt1 = rawType.toLowerCase().replace(/\s+/g, '').startsWith('tinyint(1)');
    const isAggregateCall = SQL_AGGREGATE_CALL_RE.test(name.trim());
    const projection = lookupProjection(scan, name);
    const sqlAggFn = projection?.sqlAggFn ?? extractAggFnFromCallLabel(name);

    // Full scan (bounded to FULL_SCAN_LIMIT) for distinctCount, ranges, lengths
    const distinctSet = new Set<string>();
    let nonNullCount = 0;
    let maxLabelLength = 0;
    let minNumber: number | undefined;
    let maxNumber: number | undefined;
    let allIntegers = true;
    let hasNegative = false;
    let numericCountAll = 0;
    const stringLengths: number[] = [];

    for (let i = 0; i < scanLimit; i++) {
      const val = getRawCell(rows[i], name);
      if (val === null || val === undefined || (typeof val === 'string' && val.trim() === '')) {
        distinctSet.add('\0NULL');
        continue;
      }
      nonNullCount++;
      const str = String(val).trim();
      distinctSet.add(str);
      if (str.length > maxLabelLength) maxLabelLength = str.length;
      stringLengths.push(str.length);

      const num = parseNumericValue(val);
      if (num !== null) {
        numericCountAll++;
        if (minNumber === undefined || num < minNumber) minNumber = num;
        if (maxNumber === undefined || num > maxNumber) maxNumber = num;
        if (!Number.isInteger(num)) allIntegers = false;
        if (num < 0) hasNegative = true;
      }
    }

    // 1. Empty column
    if (nonNullCount === 0) {
      return {
        name,
        label: name,
        typeName: rawType,
        role: 'empty',
        isAggregateCall,
        sqlAggFn,
        isAdditiveMeasure: false,
        unit: { kind: 'none' },
        distinctCount: 0,
        nonNullCount: 0,
        maxLabelLength: 0
      };
    }

    // Collect sample values (up to SAMPLE_LIMIT non-null values)
    const sampleStrings: string[] = [];
    const sampleNumbers: number[] = [];
    let sampleNonNull = 0;
    let sampleBoolCount = 0;
    let sampleNumericCount = 0;

    for (let i = 0; i < sampleLimit; i++) {
      const val = getRawCell(rows[i], name);
      if (val === null || val === undefined || (typeof val === 'string' && val.trim() === '')) {
        continue;
      }
      sampleNonNull++;
      if (typeof val === 'boolean') {
        sampleBoolCount++;
      } else {
        sampleStrings.push(String(val).trim());
      }
      const num = parseNumericValue(val);
      if (num !== null) {
        sampleNumericCount++;
        sampleNumbers.push(num);
      }
    }

    let role: ColumnRole;
    let temporalGranularity: TemporalGranularity | undefined;

    // 3. Temporal check
    if (SQL_TEMPORAL_TYPES.has(normType)) {
      role = 'temporal';
      temporalGranularity =
        normType === 'year'
          ? 'year'
          : normType === 'date'
            ? 'day'
            : detectTemporalFromStrings(sampleStrings) ?? 'datetime';
    } else {
      const strTemporal = detectTemporalFromStrings(sampleStrings);
      const calTemporal =
        sampleNonNull > 0 && sampleNumericCount / sampleNonNull >= 0.8
          ? detectTemporalFromCalendarInts(name, sampleNumbers)
          : null;

      if (strTemporal) {
        role = 'temporal';
        temporalGranularity = strTemporal;
      } else if (calTemporal) {
        role = 'temporal';
        temporalGranularity = calTemporal;
      } else if (
        // 4. Boolean -> category
        isTinyInt1 ||
        SQL_BOOLEAN_TYPES.has(normType) ||
        (sampleNonNull > 0 && sampleBoolCount / sampleNonNull >= 0.9)
      ) {
        role = 'category';
      } else if (
        // 5. Numeric probe (measure vs narrow surrogate identifier).
        // Explicit SQL string columns (varchar/char/text) like postal_code='11511' stay strings
        // unless their values are explicitly typed numeric or typeName is absent.
        SQL_NUMERIC_TYPES.has(normType) ||
        (!SQL_STRING_TYPES.has(normType) && sampleNonNull > 0 && sampleNumericCount / sampleNonNull >= 0.8)
      ) {
        if (isAggregateCall || sqlAggFn !== null) {
          role = 'measure';
        } else if (
          semanticIndex.unambiguousPkNames.has(name.toLowerCase()) ||
          NARROW_NUMERIC_ID_RE.test(name)
        ) {
          role = 'identifier';
        } else {
          role = 'measure';
        }
      } else {
        // 6. Non-numeric strings (narrow PII/surrogate vs long_text vs category)
        const uuidHits = sampleStrings.filter(s => UUID_RE.test(s)).length;
        const emailHits = sampleStrings.filter(s => s.includes('@') && /\S+@\S+\.\S+/.test(s)).length;
        const urlHits = sampleStrings.filter(s => URL_RE.test(s)).length;
        const phoneHits = sampleStrings.filter(s => PHONE_RE.test(s)).length;
        const sCount = sampleStrings.length || 1;

        if (
          uuidHits / sCount >= 0.7 ||
          emailHits / sCount >= 0.7 ||
          urlHits / sCount >= 0.7 ||
          phoneHits / sCount >= 0.7 ||
          NARROW_STRING_ID_RE.test(name)
        ) {
          role = 'identifier';
        } else if (medianLength(stringLengths) > 50 || maxLabelLength > 90) {
          role = 'long_text';
        } else {
          role = 'category';
        }
      }
    }

    const hasNumericStats = numericCountAll > 0;
    const unit: UnitKind =
      role === 'measure'
        ? resolveMeasureUnit(
            name,
            sqlAggFn,
            projection,
            scan,
            semanticIndex,
            hasNumericStats ? minNumber : undefined,
            hasNumericStats ? maxNumber : undefined,
            hasNumericStats ? allIntegers : undefined
          )
        : { kind: 'none' };

    const isAdditiveMeasure =
      role === 'measure' ? computeIsAdditive(name, sqlAggFn, unit) : false;

    return {
      name,
      label: name,
      typeName: rawType,
      role,
      isAggregateCall,
      sqlAggFn,
      isAdditiveMeasure,
      temporalGranularity,
      unit,
      distinctCount: distinctSet.size,
      nonNullCount,
      maxLabelLength,
      minNumber: hasNumericStats ? minNumber : undefined,
      maxNumber: hasNumericStats ? maxNumber : undefined,
      allIntegers: hasNumericStats ? allIntegers : undefined,
      hasNegative: hasNumericStats ? hasNegative : undefined
    };
  });
}
