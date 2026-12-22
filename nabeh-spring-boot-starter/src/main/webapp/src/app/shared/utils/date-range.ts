import { TimePreset } from '../../core/models/saved-query.models';

/** Converts a relative preset (`24h`, `7d`, `30d`) to an ISO-8601 UTC lower bound. */
export function presetCutoffIso(preset: TimePreset, nowMs = Date.now()): string | null {
  switch (preset) {
    case '24h':
      return new Date(nowMs - 86_400_000).toISOString();
    case '7d':
      return new Date(nowMs - 7 * 86_400_000).toISOString();
    case '30d':
      return new Date(nowMs - 30 * 86_400_000).toISOString();
    default:
      return null;
  }
}

/** Parses an HTML `<input type="datetime-local">` value in the browser's local zone into ISO-8601 UTC. */
export function localDateTimeToIso(value: string): string | null {
  const trimmed = value.trim();
  if (!trimmed) return null;
  const parsed = new Date(trimmed);
  return Number.isNaN(parsed.getTime()) ? null : parsed.toISOString();
}

/** Returns true when both `from` and `to` datetime-local bounds are populated and inverted (`from > to`). */
export function isDateRangeInvalid(fromValue: string, toValue: string): boolean {
  if (!fromValue.trim() || !toValue.trim()) return false;
  const fromMs = new Date(fromValue).getTime();
  const toMs = new Date(toValue).getTime();
  return !Number.isNaN(fromMs) && !Number.isNaN(toMs) && fromMs > toMs;
}

/** Formats a `datetime-local` value concisely for active filter chips. */
export function formatShortLocalDateTime(value: string, formatLocale = 'en-GB'): string {
  const trimmed = value.trim();
  if (!trimmed) return '…';
  const parsed = new Date(trimmed);
  if (Number.isNaN(parsed.getTime())) return trimmed;
  try {
    return new Intl.DateTimeFormat(formatLocale, {
      day: '2-digit',
      month: 'short',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
      numberingSystem: 'latn'
    }).format(parsed);
  } catch {
    return trimmed;
  }
}
