import {
  ApplicationConfig,
  inject,
  isDevMode,
  provideAppInitializer,
  provideBrowserGlobalErrorListeners,
  provideZoneChangeDetection
} from '@angular/core';
import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { TranslocoService, provideTransloco } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { ConfirmationService, MessageService } from 'primeng/api';
import { providePrimeNG } from 'primeng/config';
import { firstValueFrom, forkJoin } from 'rxjs';
import { NabehTheme } from './nabeh-theme';
import { csrfInterceptor } from './core/interceptors/csrf.interceptor';
import { AuthService } from './core/services/auth.service';
import { LayoutService } from './core/services/layout.service';
import { NabehTranslocoLoader } from './core/services/i18n-loader.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideZoneChangeDetection({ eventCoalescing: true }),
    provideAnimationsAsync(),
    provideHttpClient(withFetch(), withInterceptors([csrfInterceptor])),
    provideTransloco({
      config: {
        availableLangs: ['en', 'ar'],
        defaultLang: 'en',
        fallbackLang: 'en',
        reRenderOnLangChange: true,
        prodMode: !isDevMode()
      },
      loader: NabehTranslocoLoader
    }),
    provideTranslocoMessageformat(),
    // Wait for both enabled locales and /api/me before resolving the UI locale once,
    // so an inferred fallback never overwrites the user's OIDC preferredLocale.
    provideAppInitializer(async () => {
      const auth = inject(AuthService);
      const layout = inject(LayoutService);
      const transloco = inject(TranslocoService);
      await firstValueFrom(forkJoin([layout.loadLocales(), auth.loadCurrentUser()]));
      const chosen = layout.resolveInitialLocale(auth.currentUser()?.preferredLocale);
      await firstValueFrom(transloco.load(chosen));
      layout.applyLocale(chosen, { persist: false });
    }),
    MessageService,
    ConfirmationService,
    providePrimeNG({
      theme: {
        preset: NabehTheme,
        options: {
          darkModeSelector: '[data-bs-theme="dark"]'
        }
      }
    })
  ]
};
