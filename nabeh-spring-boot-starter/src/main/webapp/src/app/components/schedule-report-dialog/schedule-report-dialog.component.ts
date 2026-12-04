import { Component, effect, inject, input, model, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { DialogModule } from 'primeng/dialog';
import { ButtonModule } from 'primeng/button';
import { ApiService } from '../../core/services/api.service';
import { ReportService } from '../../core/services/report.service';
import { ReportStatusResponse } from '../../core/models/report.models';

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
  readonly visible = model(false);

  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);
  private readonly reports = inject(ReportService);

  readonly report = signal<ReportStatusResponse | null>(null);
  readonly missing = signal(false);

  constructor() {
    effect(() => {
      const id = this.reportId();
      if (!this.visible() || !id) return;
      this.report.set(null);
      this.missing.set(false);
      this.http.get<ReportStatusResponse>(this.api.reportUrl(id)).subscribe({
        next: report => this.report.set(report),
        error: (error: HttpErrorResponse) => this.missing.set(error.status === 404)
      });
    });
  }

  download(): void {
    const report = this.report();
    if (report) this.reports.download(report);
  }
}
