import { Injectable, inject, signal, computed } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, of } from 'rxjs';
import { catchError, map, tap } from 'rxjs/operators';
import { ApiService } from './api.service';

export interface CurrentUser {
  displayName: string;
  authorities: string[];
  preferredLocale?: string | null;
}

/**
 * Identity of the logged-in caller, as seen by the server-side session.
 *
 * No token ever reaches the browser: the server keeps the OIDC access/id tokens
 * and only answers `displayName` + `authorities` here.
 */
@Injectable({
  providedIn: 'root'
})
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);

  readonly currentUser = signal<CurrentUser | null>(null);
  readonly isAuthenticated = computed(() => this.currentUser() !== null);

  /**
   * Called once at startup (see `app.config.ts`).
   *
   * Spring Security redirects unauthenticated page loads to `/nabeh/login` at
   * the HTTP layer, before Angular bootstraps. This call therefore normally
   * succeeds. If the SPA is served without Spring Security (dev proxy, CDN), it
   * fails and the app renders without a user chip — no redirect loop.
   */
  loadCurrentUser(): Observable<void> {
    return this.http.get<CurrentUser>(this.api.meUrl).pipe(
      tap(user => this.currentUser.set(user)),
      map(() => void 0),
      catchError(() => of(void 0))
    );
  }

  /**
   * POST to Spring Security's logout endpoint (CSRF-protected). The server
   * answers 302 → `/nabeh/login`, which fetch follows, so both the success and
   * error paths end with a full navigation to the login page.
   */
  logout(): void {
    this.http.post(this.api.logoutUrl, {}, { responseType: 'text' }).subscribe({
      next: () => window.location.href = this.api.loginUrl,
      error: () => window.location.href = this.api.loginUrl
    });
  }
}
