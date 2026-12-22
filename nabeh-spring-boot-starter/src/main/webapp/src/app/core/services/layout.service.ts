import { Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { TranslocoService } from '@jsverse/transloco';
import { PrimeNG } from 'primeng/config';
import { Observable, catchError, map, of, tap } from 'rxjs';
import { LocaleMetadata, LocalesResponse } from '../models/nabeh.models';
import { ApiService } from './api.service';

export type ShellView = 'chat' | 'catalog' | 'saved' | 'scheduled' | 'reports' | 'setup';
export type PanelSection = 'ask';

const LOCALE_COOKIE = 'nabeh-locale';
const COOKIE_MAX_AGE_SECONDS = 31_536_000;
const FALLBACK_LOCALES: LocaleMetadata[] = [
  { tag: 'en', englishName: 'English', nativeName: 'English', direction: 'ltr', formatLocale: 'en-GB' },
  { tag: 'ar', englishName: 'Arabic', nativeName: 'العربية', direction: 'rtl', formatLocale: 'ar' }
];

/**
 * Shell state and single frontend owner of active locale, text direction,
 * cookie-only locale persistence, and locale-aware date/number formatting.
 */
@Injectable({
  providedIn: 'root'
})
export class LayoutService {
  private readonly http = inject(HttpClient, { optional: true });
  private readonly api = inject(ApiService, { optional: true });
  private readonly transloco = inject(TranslocoService, { optional: true });
  private readonly primeNg = inject(PrimeNG, { optional: true });

  readonly view = signal<ShellView>('chat');
  readonly panel = signal<PanelSection>('ask');
  /** Desktop column. Collapsed when false. */
  readonly sidebarOpen = signal(true);
  /** Narrow layout: the panel is an overlay drawer. */
  readonly mobileOpen = signal(false);
  readonly narrow = signal(false);
  readonly paletteOpen = signal(false);

  readonly availableLocales = signal<LocaleMetadata[]>(FALLBACK_LOCALES);
  readonly defaultLocale = signal<string>('en');
  readonly locale = signal<string>('en');

  readonly activeLocaleMeta = computed<LocaleMetadata>(() => {
    const tag = this.locale();
    return (
      this.availableLocales().find(l => l.tag.toLowerCase() === tag.toLowerCase()) ??
      this.availableLocales()[0] ??
      FALLBACK_LOCALES[0]
    );
  });

  readonly direction = computed<'ltr' | 'rtl'>(() => this.activeLocaleMeta().direction);
  readonly formatLocale = computed<string>(() => this.activeLocaleMeta().formatLocale || this.locale());
  readonly languagesDisplay = computed<string>(() =>
    this.availableLocales().map(l => l.nativeName).join(', ')
  );

  readonly panelCollapsed = computed(() => {
    if (this.view() !== 'chat') return true;
    return this.narrow() ? !this.mobileOpen() : !this.sidebarOpen();
  });

  constructor() {
    if (typeof window === 'undefined') return;
    const query = window.matchMedia('(max-width: 880px)');
    const apply = () => this.narrow.set(query.matches);
    apply();
    query.addEventListener('change', apply);
  }

  /**
   * Loads enabled locale metadata from the backend, falling back to static `./i18n/locales.json`.
   * Called once during `provideAppInitializer` before resolving the initial locale.
   */
  loadLocales(): Observable<void> {
    if (!this.http || !this.api) {
      return of(void 0);
    }
    const url = this.api.i18nLocalesUrl;
    const fallbackUrl = this.api.staticI18nLocalesUrl;
    return this.http.get<LocalesResponse>(url).pipe(
      catchError(() => this.http!.get<LocalesResponse>(fallbackUrl)),
      tap(res => {
        if (res?.locales?.length) {
          this.availableLocales.set(res.locales);
          this.defaultLocale.set(res.defaultLocale || res.locales[0].tag);
        }
      }),
      map(() => void 0),
      catchError(() => of(void 0))
    );
  }

  /**
   * Resolves the initial UI locale exactly once after both `/api/i18n/locales`
   * and `/api/me` have settled. Never persists an inferred fallback cookie so
   * OIDC `preferredLocale` is not shadowed on subsequent visits.
   */
  resolveInitialLocale(preferredLocale?: string | null): string {
    const cookieTag = this.matchEnabledTag(readCookie(LOCALE_COOKIE));
    const preferredTag = this.matchEnabledTag(preferredLocale);
    const browserTag = this.matchBrowserLocale();
    const defaultTag = this.matchEnabledTag(this.defaultLocale()) ?? this.availableLocales()[0]?.tag ?? 'en';
    const chosen = cookieTag ?? preferredTag ?? browserTag ?? defaultTag;
    this.applyLocale(chosen, { persist: false });
    return chosen;
  }

  showChat(section: PanelSection = 'ask'): void {
    this.view.set('chat');
    this.panel.set(section);
    this.sidebarOpen.set(true);
    if (this.narrow()) this.mobileOpen.set(true);
  }

  showCatalog(): void {
    this.view.set('catalog');
    this.mobileOpen.set(false);
  }

  showSaved(): void {
    this.view.set('saved');
    this.mobileOpen.set(false);
  }

  showSchedules(): void {
    this.view.set('scheduled');
    this.mobileOpen.set(false);
  }

  showReports(): void {
    this.view.set('reports');
    this.mobileOpen.set(false);
  }

  showSetup(): void {
    this.view.set('setup');
    this.mobileOpen.set(false);
  }

  closePanel(): void {
    this.sidebarOpen.set(false);
    this.mobileOpen.set(false);
  }

  togglePanel(): void {
    if (this.view() !== 'chat') return;
    if (this.narrow()) {
      this.mobileOpen.update(open => !open);
    } else {
      this.sidebarOpen.update(open => !open);
    }
  }

  togglePalette(): void {
    this.paletteOpen.update(open => !open);
  }

  selectLocale(tag: string): void {
    this.applyLocale(tag, { persist: true });
  }

  toggleLocale(): void {
    const locales = this.availableLocales();
    if (locales.length <= 1) return;
    const currentIdx = locales.findIndex(l => l.tag.toLowerCase() === this.locale().toLowerCase());
    const next = locales[(currentIdx + 1) % locales.length];
    this.applyLocale(next.tag, { persist: true });
  }

  applyLocale(tag: string, options: { persist?: boolean } = {}): void {
    const resolved = this.matchEnabledTag(tag) ?? this.defaultLocale();
    const meta = this.availableLocales().find(l => l.tag.toLowerCase() === resolved.toLowerCase()) ?? FALLBACK_LOCALES[0];
    this.locale.set(resolved);
    if (typeof document !== 'undefined') {
      document.documentElement.lang = resolved;
      document.documentElement.dir = meta.direction;
      if (options.persist) {
        const path = this.api?.basePath || '/nabeh';
        const secure = typeof window !== 'undefined' && window.location.protocol === 'https:' ? '; Secure' : '';
        document.cookie = `${LOCALE_COOKIE}=${encodeURIComponent(resolved)}; Path=${path}; SameSite=Lax; Max-Age=${COOKIE_MAX_AGE_SECONDS}${secure}`;
      }
    }
    if (this.transloco) {
      this.transloco.setActiveLang(resolved);
      this.transloco.selectTranslation(resolved).subscribe({
        next: () => this.applyPrimeNgTranslation(meta.formatLocale || resolved),
        error: () => this.applyPrimeNgTranslation(meta.formatLocale || resolved)
      });
    } else {
      this.applyPrimeNgTranslation(meta.formatLocale || resolved);
    }
  }

  /**
   * Formats dates using the active `formatLocale` with Latin digits (`nu-latn`)
   * so timestamps stay consistent with data-product numbers across LTR/RTL locales.
   */
  formatDateTime(iso: string | Date | null | undefined, options: Intl.DateTimeFormatOptions): string {
    if (!iso) return '—';
    const d = iso instanceof Date ? iso : new Date(iso);
    if (Number.isNaN(d.getTime())) return '—';
    try {
      return new Intl.DateTimeFormat(this.formatLocale(), {
        ...options,
        numberingSystem: 'latn'
      }).format(d);
    } catch {
      return d.toISOString();
    }
  }

  /** Formats counts using `nu-latn` so data values keep Latin digits in Arabic. */
  formatNumber(value: number | null | undefined): string {
    if (value === undefined || value === null) return '—';
    try {
      return new Intl.NumberFormat(this.formatLocale(), { numberingSystem: 'latn' }).format(value);
    } catch {
      return String(value);
    }
  }

  private applyPrimeNgTranslation(formatLocale: string): void {
    if (!this.primeNg) return;
    try {
      const longDay = new Intl.DateTimeFormat(formatLocale, { weekday: 'long', timeZone: 'UTC' });
      const shortDay = new Intl.DateTimeFormat(formatLocale, { weekday: 'short', timeZone: 'UTC' });
      const narrowDay = new Intl.DateTimeFormat(formatLocale, { weekday: 'narrow', timeZone: 'UTC' });
      const longMonth = new Intl.DateTimeFormat(formatLocale, { month: 'long', timeZone: 'UTC' });
      const shortMonth = new Intl.DateTimeFormat(formatLocale, { month: 'short', timeZone: 'UTC' });
      // 2024-01-07 is a Sunday in UTC
      const days = Array.from({ length: 7 }, (_, i) => new Date(Date.UTC(2024, 0, 7 + i)));
      const months = Array.from({ length: 12 }, (_, i) => new Date(Date.UTC(2024, i, 15)));
      const t = (key: string, fallback: string) => {
        if (!this.transloco) return fallback;
        const val = this.transloco.translate(key);
        return val && val !== key ? val : fallback;
      };
      this.primeNg.setTranslation({
        dayNames: days.map(d => longDay.format(d)),
        dayNamesShort: days.map(d => shortDay.format(d)),
        dayNamesMin: days.map(d => narrowDay.format(d)),
        monthNames: months.map(m => longMonth.format(m)),
        monthNamesShort: months.map(m => shortMonth.format(m)),
        today: t('primeng.today', 'Today'),
        clear: t('primeng.clear', 'Clear'),
        emptyMessage: t('primeng.emptyMessage', 'No results found'),
        emptyFilterMessage: t('primeng.emptyFilterMessage', 'No results found')
      });
    } catch {
      // Ignore Intl errors in constrained test runtimes
    }
  }

  private matchBrowserLocale(): string | null {
    if (typeof navigator === 'undefined') return null;
    const candidates = navigator.languages?.length ? navigator.languages : [navigator.language];
    for (const raw of candidates) {
      const match = this.matchEnabledTag(raw);
      if (match) return match;
    }
    return null;
  }

  private matchEnabledTag(raw: string | null | undefined): string | null {
    if (!raw || !raw.trim()) return null;
    const normalized = raw.trim().replace(/_/g, '-').toLowerCase();
    const locales = this.availableLocales();
    const exact = locales.find(l => l.tag.toLowerCase() === normalized);
    if (exact) return exact.tag;
    const dash = normalized.indexOf('-');
    if (dash > 0) {
      const primary = normalized.slice(0, dash);
      const byPrimary = locales.find(l => l.tag.toLowerCase() === primary);
      if (byPrimary) return byPrimary.tag;
    }
    return null;
  }
}

function readCookie(name: string): string | null {
  if (typeof document === 'undefined' || !document.cookie) return null;
  const prefix = `${encodeURIComponent(name)}=`;
  for (const part of document.cookie.split(';')) {
    const trimmed = part.trim();
    if (trimmed.startsWith(prefix)) {
      try {
        return decodeURIComponent(trimmed.slice(prefix.length));
      } catch {
        return null;
      }
    }
  }
  return null;
}
