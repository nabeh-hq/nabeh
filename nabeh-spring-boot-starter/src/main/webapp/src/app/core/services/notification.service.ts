import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpResponse } from '@angular/common/http';
import { Observable } from 'rxjs';
import { ApiService } from './api.service';
import {
  NotificationCapabilities,
  NotificationItem,
  NotificationPage,
  NotificationReadAllResponse,
  NotificationUnreadCount
} from '../models/notification.models';

const UNREAD_POLL_INTERVAL_MS = 30_000;

@Injectable({
  providedIn: 'root'
})
export class NotificationService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);
  private readonly destroyRef = inject(DestroyRef);

  readonly capabilities = signal<NotificationCapabilities | null>(null);
  readonly items = signal<NotificationItem[]>([]);
  readonly unreadCount = signal(0);
  readonly loading = signal(false);
  readonly pollingHalted = signal(false);

  readonly enabled = computed(() => this.capabilities()?.enabled === true);
  readonly inAppEnabled = computed(() => this.enabled() && this.capabilities()?.inAppEnabled === true);
  readonly emailEnabled = computed(() => this.enabled() && this.capabilities()?.emailEnabled === true);

  private pollTimer: ReturnType<typeof setInterval> | null = null;
  private listenersAttached = false;
  private destroyed = false;

  private readonly onFocusOrVisible = (): void => {
    if (this.destroyed || this.pollingHalted() || !this.inAppEnabled()) return;
    if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
    this.refreshUnreadCount();
  };

  constructor() {
    this.destroyRef.onDestroy(() => {
      this.destroyed = true;
      this.stopPolling();
      this.detachListeners();
    });
  }

  loadCapabilities(): void {
    this.observeResponse(
      this.http.get<NotificationCapabilities>(this.api.notificationCapabilitiesUrl, { observe: 'response' }),
      caps => {
        if (!caps || typeof caps.enabled !== 'boolean') return;
        this.capabilities.set(caps);
        if (caps.enabled && caps.inAppEnabled) {
          this.pollingHalted.set(false);
          this.attachListeners();
          this.refreshUnreadCount();
          this.startPolling();
        } else {
          this.stopPolling();
        }
      },
      () => this.capabilities.set(null)
    );
  }

  refreshUnreadCount(): void {
    if (this.destroyed || this.pollingHalted() || !this.inAppEnabled()) return;
    this.observeResponse(
      this.http.get<NotificationUnreadCount>(this.api.notificationUnreadCountUrl, { observe: 'response' }),
      body => {
        if (!body || typeof body.unreadCount !== 'number') {
          this.haltPolling();
          return;
        }
        this.unreadCount.set(body.unreadCount);
      }
    );
  }

  loadFeed(page = 0, size = 20, unreadOnly = false): void {
    if (!this.inAppEnabled()) return;
    this.loading.set(true);
    this.observeResponse(
      this.http.get<NotificationPage>(this.api.notificationsUrl, {
        observe: 'response',
        params: { page: String(page), size: String(size), unreadOnly: String(unreadOnly) }
      }),
      body => {
        this.loading.set(false);
        if (!body || !Array.isArray(body.items)) return;
        this.items.set(body.items);
        this.unreadCount.set(body.unreadCount ?? body.items.filter(item => !item.read).length);
      },
      () => this.loading.set(false),
      () => this.loading.set(false)
    );
  }

  markRead(notificationId: string): void {
    const wasUnread = this.items().some(item => item.notificationId === notificationId && !item.read);
    this.http.post<void>(this.api.notificationReadUrl(notificationId), {}).subscribe({
      next: () => {
        const readAt = new Date().toISOString();
        this.items.update(list =>
          list.map(item =>
            item.notificationId === notificationId ? { ...item, read: true, readAt: item.readAt ?? readAt } : item
          )
        );
        if (wasUnread) {
          this.unreadCount.update(count => Math.max(0, count - 1));
        }
      },
      error: (error: HttpErrorResponse) => this.handleError(error)
    });
  }

  markAllRead(): void {
    this.http.post<NotificationReadAllResponse>(this.api.notificationReadAllUrl, {}).subscribe({
      next: () => {
        const readAt = new Date().toISOString();
        this.items.update(list => list.map(item => ({ ...item, read: true, readAt: item.readAt ?? readAt })));
        this.unreadCount.set(0);
      },
      error: (error: HttpErrorResponse) => this.handleError(error)
    });
  }

  dismiss(notificationId: string): void {
    const wasUnread = this.items().some(item => item.notificationId === notificationId && !item.read);
    this.http.delete<void>(this.api.notificationUrl(notificationId)).subscribe({
      next: () => {
        this.items.update(list => list.filter(item => item.notificationId !== notificationId));
        if (wasUnread) {
          this.unreadCount.update(count => Math.max(0, count - 1));
        }
      },
      error: (error: HttpErrorResponse) => this.handleError(error)
    });
  }

  private observeResponse<T>(
    request$: Observable<HttpResponse<T>>,
    onBody: (body: T | null) => void,
    onNonAuthError?: () => void,
    onRedirect?: () => void
  ): void {
    request$.subscribe({
      next: response => {
        if (this.isLoginRedirectResponse(response)) {
          onRedirect?.();
          this.haltPolling();
          return;
        }
        onBody(response.body ?? null);
      },
      error: (error: HttpErrorResponse) => {
        if (this.handleError(error)) {
          onRedirect?.();
          return;
        }
        onNonAuthError?.();
      }
    });
  }

  private handleError(error: HttpErrorResponse): boolean {
    if (this.isSessionExpiredError(error)) {
      this.haltPolling();
      return true;
    }
    return false;
  }

  private startPolling(): void {
    if (this.pollTimer || this.destroyed || this.pollingHalted()) return;
    this.pollTimer = setInterval(() => {
      if (this.destroyed || this.pollingHalted() || !this.inAppEnabled()) return;
      if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return;
      this.refreshUnreadCount();
    }, UNREAD_POLL_INTERVAL_MS);
  }

  private stopPolling(): void {
    if (this.pollTimer) {
      clearInterval(this.pollTimer);
      this.pollTimer = null;
    }
  }

  private haltPolling(): void {
    this.pollingHalted.set(true);
    this.stopPolling();
  }

  private attachListeners(): void {
    if (this.listenersAttached || typeof window === 'undefined' || typeof document === 'undefined') {
      return;
    }
    this.listenersAttached = true;
    window.addEventListener('focus', this.onFocusOrVisible);
    document.addEventListener('visibilitychange', this.onFocusOrVisible);
  }

  private detachListeners(): void {
    if (!this.listenersAttached || typeof window === 'undefined' || typeof document === 'undefined') {
      return;
    }
    this.listenersAttached = false;
    window.removeEventListener('focus', this.onFocusOrVisible);
    document.removeEventListener('visibilitychange', this.onFocusOrVisible);
  }

  private isLoginRedirectResponse(response: HttpResponse<unknown>): boolean {
    if (response.url && response.url.includes('/login')) {
      return true;
    }
    const contentType = response.headers?.get('content-type') || '';
    return contentType.includes('text/html');
  }

  private isSessionExpiredError(error: HttpErrorResponse): boolean {
    if (error.status === 401 || error.status === 403) {
      return true;
    }
    if (error.url && error.url.includes('/login')) {
      return true;
    }
    const contentType = error.headers?.get('content-type') || '';
    if (contentType.includes('text/html')) {
      return true;
    }
    if (typeof error.error === 'string' && /<html|<!doctype html/i.test(error.error)) {
      return true;
    }
    const nestedText = (error.error as { text?: unknown } | null)?.text;
    return typeof nestedText === 'string' && /<html|<!doctype html/i.test(nestedText);
  }
}
