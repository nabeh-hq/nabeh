import { Component, DestroyRef, effect, inject, input, model, signal, untracked } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { DialogModule } from 'primeng/dialog';
import { ButtonModule } from 'primeng/button';
import { Subscription } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { ReportService } from '../../core/services/report.service';
import { ReportStatusResponse, isActiveReport } from '../../core/models/report.models';

const POLL_INTERVAL_MS = 3000;
const MAX_POLL_DURATION_MS = 15 * 60 * 1000;

@Component({
  selector: 'nabeh-schedule-report-dialog',
  standalone: true,
  imports: [CommonModule, DialogModule, ButtonModule],
  templateUrl: './schedule-report-dialog.component.html',
  styleUrls: ['./schedule-report-dialog.component.scss']
})
export class ScheduleReportDialogComponent {
  readonly reportId = input<string | null>(null);
  readonly scheduleName = input('');
  readonly autoDownload = input(false);
  readonly visible = model(false);

  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);
  private readonly reports = inject(ReportService);
  private readonly destroyRef = inject(DestroyRef);

  readonly report = signal<ReportStatusResponse | null>(null);
  readonly missing = signal(false);

  /** Non-reactive guard ensuring auto-download fires at most once per reportId while open. */
  private autoDownloadedId: string | null = null;
  private pollTimer: ReturnType<typeof setTimeout> | null = null;
  private activeSub: Subscription | null = null;
  private pollStartedAt = 0;
  private pollingReportId: string | null = null;
  private destroyed = false;

  private readonly onVisibilityChange = (): void => {
    if (this.destroyed || !this.pollingReportId || !untracked(() => this.visible())) return;
    if (typeof document !== 'undefined' && document.visibilityState === 'visible') {
      this.clearPollTimer();
      this.fetchOnce(this.pollingReportId, false);
    }
  };

  constructor() {
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', this.onVisibilityChange);
    }

    this.destroyRef.onDestroy(() => {
      this.destroyed = true;
      this.stopPolling();
      if (typeof document !== 'undefined') {
        document.removeEventListener('visibilitychange', this.onVisibilityChange);
      }
    });

    effect(() => {
      const visible = this.visible();
      const id = this.reportId();
      untracked(() => {
        if (!visible) {
          this.autoDownloadedId = null;
          this.stopPolling();
          return;
        }
        if (!id) return;
        this.stopPolling();
        this.report.set(null);
        this.missing.set(false);
        this.pollStartedAt = Date.now();
        this.pollingReportId = id;
        this.fetchOnce(id, true);
      });
    });
  }

  download(): void {
    const report = this.report();
    if (report) this.reports.downloadInPlace(report, true);
  }

  private fetchOnce(id: string, initial: boolean): void {
    if (this.destroyed) return;
    this.activeSub?.unsubscribe();
    this.activeSub = this.http.get<ReportStatusResponse>(this.api.reportUrl(id)).subscribe({
      next: fetched => {
        if (this.destroyed || this.pollingReportId !== id) return;
        this.report.set(fetched);
        if (isActiveReport(fetched)) {
          this.scheduleNextPoll(id);
          return;
        }
        this.stopPolling();
        if (
          fetched.status === 'READY' &&
          untracked(() => this.autoDownload()) &&
          untracked(() => this.visible()) &&
          this.autoDownloadedId !== fetched.reportId
        ) {
          this.autoDownloadedId = fetched.reportId;
          this.reports.downloadInPlace(fetched, false);
        }
      },
      error: (error: HttpErrorResponse) => {
        if (this.destroyed || this.pollingReportId !== id) return;
        if (error.status === 404) {
          this.missing.set(true);
          this.stopPolling();
          return;
        }
        if (!initial && Date.now() - this.pollStartedAt < MAX_POLL_DURATION_MS) {
          this.scheduleNextPoll(id);
        } else {
          this.stopPolling();
        }
      }
    });
  }

  private scheduleNextPoll(id: string): void {
    this.clearPollTimer();
    if (this.destroyed || this.pollingReportId !== id) return;
    if (Date.now() - this.pollStartedAt >= MAX_POLL_DURATION_MS) {
      this.stopPolling();
      return;
    }
    if (typeof document !== 'undefined' && document.visibilityState === 'hidden') {
      return;
    }
    this.pollTimer = setTimeout(() => {
      this.pollTimer = null;
      if (!this.destroyed && this.pollingReportId === id) {
        this.fetchOnce(id, false);
      }
    }, POLL_INTERVAL_MS);
  }

  private clearPollTimer(): void {
    if (this.pollTimer) {
      clearTimeout(this.pollTimer);
      this.pollTimer = null;
    }
  }

  private stopPolling(): void {
    this.clearPollTimer();
    this.activeSub?.unsubscribe();
    this.activeSub = null;
    this.pollingReportId = null;
  }
}
