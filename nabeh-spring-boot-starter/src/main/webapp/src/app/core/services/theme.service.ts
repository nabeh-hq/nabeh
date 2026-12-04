import { Injectable, signal } from '@angular/core';

export type AppTheme = 'light' | 'dark';
export type ThemePreference = 'system' | AppTheme;

@Injectable({
  providedIn: 'root'
})
export class ThemeService {
  private readonly storageKey = 'nabeh-theme';
  readonly currentTheme = signal<AppTheme>('light');
  readonly preference = signal<ThemePreference>('system');
  private media?: MediaQueryList;

  constructor() {
    this.initTheme();
  }

  private initTheme(): void {
    if (typeof window === 'undefined') return;

    this.media = window.matchMedia('(prefers-color-scheme: dark)');
    this.media.addEventListener('change', () => {
      if (this.preference() === 'system') {
        this.apply(this.resolve('system'));
      }
    });

    const saved = localStorage.getItem(this.storageKey);
    if (saved === 'light' || saved === 'dark' || saved === 'system') {
      this.setPreference(saved);
      return;
    }
    this.setPreference('system');
  }

  /** Stores a concrete light or dark choice. */
  setTheme(theme: AppTheme): void {
    this.setPreference(theme);
  }

  setPreference(preference: ThemePreference): void {
    this.preference.set(preference);
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(this.storageKey, preference);
    }
    this.apply(this.resolve(preference));
  }

  /** Light and dark only. Auto is chosen from the account menu. */
  toggleTheme(): void {
    this.setTheme(this.currentTheme() === 'dark' ? 'light' : 'dark');
  }

  cyclePreference(): void {
    const order: ThemePreference[] = ['system', 'light', 'dark'];
    const index = order.indexOf(this.preference());
    this.setPreference(order[(index + 1) % order.length]);
  }

  private resolve(preference: ThemePreference): AppTheme {
    if (preference === 'light' || preference === 'dark') return preference;
    return this.media?.matches ? 'dark' : 'light';
  }

  private apply(theme: AppTheme): void {
    this.currentTheme.set(theme);
    if (typeof document === 'undefined') return;
    document.documentElement.setAttribute('data-bs-theme', theme);
    document.documentElement.classList.toggle('app-dark', theme === 'dark');
  }
}

