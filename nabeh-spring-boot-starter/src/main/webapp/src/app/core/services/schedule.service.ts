import { Injectable, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { MessageService } from 'primeng/api';
import { Observable, tap } from 'rxjs';
import { ApiService } from './api.service';
import { ReportStatusResponse } from '../models/report.models';
import { Schedule, ScheduleRequest, ScheduleRun } from '../models/saved-query.models';

export interface SchedulePage {
  items: Schedule[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
  nextCursor?: string | null;
}

export interface RunsPage {
  items: ScheduleRun[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
}

@Injectable({ providedIn: 'root' })
export class ScheduleService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);
  private readonly messages = inject(MessageService);

  readonly items = signal<Schedule[]>([]);
  readonly loading = signal(false);
  readonly loadError = signal(false);
  readonly filter = signal('');
  readonly savedQueryId = signal<string | null>(null);
  readonly page = signal(0);
  readonly size = signal(20);
  readonly total = signal(0);

  refresh(): void {
    const params: Record<string, string> = {
      page: String(this.page()),
      size: String(this.size())
    };
    const query = this.filter().trim();
    const savedQueryId = this.savedQueryId();
    if (query) params['q'] = query;
    if (savedQueryId) params['savedQueryId'] = savedQueryId;
    this.loading.set(true);
    this.loadError.set(false);
    this.http.get<SchedulePage>(`${this.api.basePath}/api/schedules`, { params }).subscribe({
      next: page => {
        const total = page.total ?? page.items.length;
        if (page.items.length === 0 && this.page() > 0 && total > 0) {
          const last = Math.max(0, Math.ceil(total / this.size()) - 1);
          this.page.set(Math.min(this.page() - 1, last));
          this.refresh();
          return;
        }
        this.loading.set(false);
        this.items.set(page.items);
        this.total.set(total);
      },
      error: () => {
        this.loading.set(false);
        this.loadError.set(true);
      }
    });
  }

  runs(scheduleId: string, page: number, size: number): Observable<RunsPage> {
    return this.http.get<RunsPage>(`${this.api.basePath}/api/schedules/${encodeURIComponent(scheduleId)}/runs`, {
      params: { page: String(page), size: String(size) }
    });
  }

  /** Non-mutating lookup used by inspectors to show schedules tied to one saved query. */
  listForSavedQuery(savedQueryId: string, size = 5): Observable<SchedulePage> {
    return this.http.get<SchedulePage>(`${this.api.basePath}/api/schedules`, {
      params: { savedQueryId, page: '0', size: String(size) }
    });
  }

  create(savedQueryId: string, request: ScheduleRequest): Observable<Schedule> {
    return this.http
      .post<Schedule>(`${this.api.basePath}/api/saved-queries/${encodeURIComponent(savedQueryId)}/schedules`, request)
      .pipe(tap(() => this.refresh()));
  }

  patch(scheduleId: string, request: ScheduleRequest): Observable<Schedule> {
    return this.http
      .patch<Schedule>(`${this.api.basePath}/api/schedules/${encodeURIComponent(scheduleId)}`, request)
      .pipe(tap(() => this.refresh()));
  }

  remove(scheduleId: string): Observable<void> {
    return this.http.delete<void>(`${this.api.basePath}/api/schedules/${encodeURIComponent(scheduleId)}`).pipe(
      tap(() => {
        this.messages.add({ severity: 'success', summary: 'Schedule deleted', life: 3000 });
        this.refresh();
      })
    );
  }

  runNow(scheduleId: string): Observable<ReportStatusResponse> {
    return this.http.post<ReportStatusResponse>(
      `${this.api.basePath}/api/schedules/${encodeURIComponent(scheduleId)}/run`,
      null
    ).pipe(tap(() => this.refresh()));
  }

  errorDetail(error: unknown): string {
    const body = (error as HttpErrorResponse)?.error;
    return body?.message || body?.detail || 'The schedule could not be saved.';
  }
}
