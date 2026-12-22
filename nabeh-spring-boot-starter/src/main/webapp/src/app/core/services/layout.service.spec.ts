import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { ApiService } from './api.service';
import { LayoutService } from './layout.service';

describe('LayoutService i18n and cookie persistence', () => {
  let service: LayoutService;
  let api: ApiService;

  const clearLocaleCookies = () => {
    const paths = ['/', '/nabeh', api?.basePath].filter((p): p is string => !!p);
    for (const path of new Set(paths)) {
      document.cookie = `nabeh-locale=; Path=${path}; Max-Age=0`;
    }
  };

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()]
    });
    api = TestBed.inject(ApiService);
    service = TestBed.inject(LayoutService);
    clearLocaleCookies();
  });

  afterEach(() => {
    clearLocaleCookies();
    document.documentElement.lang = 'en';
    document.documentElement.dir = 'ltr';
  });

  it('prefers OIDC preferredLocale when no cookie is set and does not persist inferred fallback cookie', () => {
    const chosen = service.resolveInitialLocale('ar');
    expect(chosen).toBe('ar');
    expect(service.locale()).toBe('ar');
    expect(service.direction()).toBe('rtl');
    expect(document.documentElement.dir).toBe('rtl');
    expect(document.cookie).not.toContain('nabeh-locale=');
  });

  it('persists nabeh-locale cookie only on explicit selectLocale', () => {
    service.selectLocale('ar');
    expect(service.locale()).toBe('ar');
    expect(service.direction()).toBe('rtl');
    expect(document.cookie).toContain('nabeh-locale=ar');
  });

  it('formats numbers with Latin digits even when locale is Arabic', () => {
    service.applyLocale('ar', { persist: false });
    expect(service.formatNumber(11)).toContain('11');
    expect(service.formatNumber(11)).not.toContain('١١');
  });
});
