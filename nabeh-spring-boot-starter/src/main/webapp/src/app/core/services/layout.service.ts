import { Injectable, computed, signal } from '@angular/core';

export type ShellView = 'chat' | 'catalog' | 'saved' | 'scheduled' | 'reports' | 'setup';
export type PanelSection = 'ask';

/**
 * Shell state for the revamp: which main view is showing, which contextual
 * panel is selected, and whether that panel is collapsed.
 */
@Injectable({
  providedIn: 'root'
})
export class LayoutService {
  readonly view = signal<ShellView>('chat');
  readonly panel = signal<PanelSection>('ask');
  /** Desktop column. Collapsed when false. */
  readonly sidebarOpen = signal(true);
  /** Narrow layout: the panel is an overlay drawer. */
  readonly mobileOpen = signal(false);
  readonly narrow = signal(false);
  readonly paletteOpen = signal(false);
  readonly locale = signal<'en' | 'ar'>('en');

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

    const savedLocale = localStorage.getItem('nabeh-locale');
    if (savedLocale === 'ar' || savedLocale === 'en') {
      this.applyLocale(savedLocale);
    }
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

  toggleLocale(): void {
    this.applyLocale(this.locale() === 'ar' ? 'en' : 'ar');
  }

  private applyLocale(locale: 'en' | 'ar'): void {
    this.locale.set(locale);
    if (typeof document === 'undefined') return;
    document.documentElement.lang = locale;
    document.documentElement.dir = locale === 'ar' ? 'rtl' : 'ltr';
    localStorage.setItem('nabeh-locale', locale);
  }
}
