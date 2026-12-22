import { Component, computed, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslocoService } from '@jsverse/transloco';
import { ButtonModule } from 'primeng/button';
import { OverlayBadgeModule } from 'primeng/overlaybadge';
import { Popover, PopoverModule } from 'primeng/popover';
import { NotificationService } from '../../core/services/notification.service';
import { ReportService } from '../../core/services/report.service';
import { LayoutService } from '../../core/services/layout.service';
import { NotificationEventType, NotificationItem } from '../../core/models/notification.models';

@Component({
  selector: 'nabeh-notification-popover',
  standalone: true,
  imports: [CommonModule, ButtonModule, OverlayBadgeModule, PopoverModule],
  templateUrl: './notification-popover.component.html',
  styleUrls: ['./notification-popover.component.scss']
})
export class NotificationPopoverComponent {
  readonly notifications = inject(NotificationService);
  private readonly reports = inject(ReportService);
  private readonly layout = inject(LayoutService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  readonly badgeText = computed(() => {
    const count = this.notifications.unreadCount();
    if (count <= 0) return '';
    return count > 99 ? '99+' : String(count);
  });

  toggle(event: Event, popover: Popover): void {
    popover.toggle(event);
    this.notifications.loadFeed();
  }

  openItem(item: NotificationItem, popover: Popover): void {
    if (!item.read) {
      this.notifications.markRead(item.notificationId);
    }
    popover.hide();
    if (item.eventType === 'REPORT_READY' && item.reportId) {
      this.reports.openReportDialog(item.reportId, '', true);
    } else {
      this.layout.showSchedules();
    }
  }

  markAllRead(): void {
    this.notifications.markAllRead();
  }

  dismiss(item: NotificationItem, event: Event): void {
    event.stopPropagation();
    this.notifications.dismiss(item.notificationId);
  }

  severityIcon(type: NotificationEventType): string {
    switch (type) {
      case 'REPORT_READY':
        return 'pi pi-check-circle notif-icon-ready';
      case 'REPORT_FAILED':
        return 'pi pi-exclamation-circle notif-icon-failed';
      case 'SCHEDULE_PAUSED':
        return 'pi pi-pause-circle notif-icon-paused';
    }
  }

  relativeTime(iso: string): string {
    const ms = Date.now() - new Date(iso).getTime();
    if (!Number.isFinite(ms) || ms < 60_000) return this.t('common.justNow', {}, 'just now');
    const mins = Math.floor(ms / 60_000);
    if (mins < 60) return this.t('common.minutesAgo', { count: mins }, `${mins}m ago`);
    const hours = Math.floor(mins / 60);
    if (hours < 24) return this.t('common.hoursAgo', { count: hours }, `${hours}h ago`);
    const days = Math.floor(hours / 24);
    if (days < 30) return this.t('common.daysAgo', { count: days }, `${days}d ago`);
    return this.layout.formatDateTime(iso, { day: '2-digit', month: 'short', year: 'numeric' });
  }

  private t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const translated = this.transloco.translate(key, params);
    return translated && translated !== key ? translated : fallback;
  }
}
