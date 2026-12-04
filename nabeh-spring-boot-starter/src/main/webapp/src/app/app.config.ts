import { ApplicationConfig, inject, provideAppInitializer, provideBrowserGlobalErrorListeners, provideZoneChangeDetection } from '@angular/core';
import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { ConfirmationService, MessageService } from 'primeng/api';
import { providePrimeNG } from 'primeng/config';
import { NabehTheme } from './nabeh-theme';
import { csrfInterceptor } from './core/interceptors/csrf.interceptor';
import { AuthService } from './core/services/auth.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideZoneChangeDetection({ eventCoalescing: true }),
    provideAnimationsAsync(),
    provideHttpClient(withFetch(), withInterceptors([csrfInterceptor])),
    // Load the logged-in identity before the first paint so the navbar renders
    // the user chip immediately. Unauthenticated page loads never reach the SPA:
    // Spring Security redirects them to /nabeh/login first.
    provideAppInitializer(() => inject(AuthService).loadCurrentUser()),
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
