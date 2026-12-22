import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Translation, TranslocoLoader } from '@jsverse/transloco';
import { Observable, catchError } from 'rxjs';
import { ApiService } from './api.service';

/**
 * Loads merged ICU catalogs from the backend (`/api/i18n/messages/{tag}`),
 * falling back to bundled canonical `./i18n/{tag}.json` assets in standalone/dev setups.
 */
@Injectable({ providedIn: 'root' })
export class NabehTranslocoLoader implements TranslocoLoader {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);

  getTranslation(lang: string): Observable<Translation> {
    return this.http.get<Translation>(this.api.i18nMessagesUrl(lang)).pipe(
      catchError(() => this.http.get<Translation>(this.api.staticI18nMessagesUrl(lang)))
    );
  }
}
