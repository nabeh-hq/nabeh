import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { PageHttpRequest, QueryResult } from '../models/nabeh.models';

@Injectable({
  providedIn: 'root'
})
export class ApiService {
  private readonly http = inject(HttpClient, { optional: true });

  get basePath(): string {
    if (typeof window === 'undefined') {
      return '/nabeh';
    }
    return window.location.pathname.replace(/\/index\.html$/, '').replace(/\/$/, '') || '/nabeh';
  }

  get schemaUrl(): string {
    return `${this.basePath}/api/schema`;
  }

  get meUrl(): string {
    return `${this.basePath}/api/me`;
  }

  get i18nLocalesUrl(): string {
    return `${this.basePath}/api/i18n/locales`;
  }

  i18nMessagesUrl(tag: string): string {
    return `${this.basePath}/api/i18n/messages/${encodeURIComponent(tag)}`;
  }

  get staticI18nLocalesUrl(): string {
    return './i18n/locales.json';
  }

  staticI18nMessagesUrl(tag: string): string {
    return `./i18n/${encodeURIComponent(tag)}.json`;
  }

  get loginUrl(): string {
    return `${this.basePath}/login`;
  }

  get logoutUrl(): string {
    return `${this.basePath}/logout`;
  }

  get askUrl(): string {
    return `${this.basePath}/api/ask`;
  }

  get streamUrl(): string {
    return `${this.basePath}/api/ask/stream`;
  }

  get askPageUrl(): string {
    return `${this.basePath}/api/ask/page`;
  }

  askPage(request: PageHttpRequest): Observable<QueryResult> {
    if (!this.http) {
      throw new Error('HttpClient is unavailable');
    }
    return this.http.post<QueryResult>(this.askPageUrl, request);
  }

  get feedbackUrl(): string {
    return `${this.basePath}/api/feedback`;
  }

  get memoryUrl(): string {
    return `${this.basePath}/api/memory`;
  }

  get chatsUrl(): string {
    return `${this.basePath}/api/chats`;
  }

  get reportsUrl(): string {
    return `${this.basePath}/api/reports`;
  }

  get savedQueriesUrl(): string {
    return `${this.basePath}/api/saved-queries`;
  }

  get savedQueryCapabilitiesUrl(): string {
    return `${this.savedQueriesUrl}/capabilities`;
  }

  savedQueryUrl(savedQueryId: string): string {
    return `${this.savedQueriesUrl}/${encodeURIComponent(savedQueryId)}`;
  }

  savedQueryRunUrl(savedQueryId: string): string {
    return `${this.savedQueryUrl(savedQueryId)}/run`;
  }

  get reportCapabilitiesUrl(): string {
    return `${this.reportsUrl}/capabilities`;
  }

  reportUrl(reportId: string): string {
    return `${this.reportsUrl}/${encodeURIComponent(reportId)}`;
  }

  reportCancelUrl(reportId: string): string {
    return `${this.reportUrl(reportId)}/cancel`;
  }

  reportDownloadUrl(reportId: string): string {
    return `${this.reportUrl(reportId)}/download`;
  }

  get notificationsUrl(): string {
    return `${this.basePath}/api/notifications`;
  }

  get notificationCapabilitiesUrl(): string {
    return `${this.notificationsUrl}/capabilities`;
  }

  get notificationUnreadCountUrl(): string {
    return `${this.notificationsUrl}/unread-count`;
  }

  get notificationReadAllUrl(): string {
    return `${this.notificationsUrl}/read-all`;
  }

  notificationUrl(notificationId: string): string {
    return `${this.notificationsUrl}/${encodeURIComponent(notificationId)}`;
  }

  notificationReadUrl(notificationId: string): string {
    return `${this.notificationUrl(notificationId)}/read`;
  }
}

