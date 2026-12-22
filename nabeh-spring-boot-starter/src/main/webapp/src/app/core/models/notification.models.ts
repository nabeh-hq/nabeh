export type NotificationEventType = 'REPORT_READY' | 'REPORT_FAILED' | 'SCHEDULE_PAUSED';
export type ScheduleNotificationEvent = 'READY' | 'FAILED' | 'PAUSED';

export interface NotificationCapabilities {
  enabled: boolean;
  inAppEnabled: boolean;
  emailEnabled: boolean;
  allowCustomRecipient: boolean;
  resolvedEmail?: string | null;
}

export interface NotificationItem {
  notificationId: string;
  eventType: NotificationEventType;
  scheduleId?: string | null;
  savedQueryId?: string | null;
  reportId?: string | null;
  title: string;
  message: string;
  read: boolean;
  readAt?: string | null;
  createdAt: string;
  expiresAt: string;
}

export interface NotificationPage {
  page: number;
  size: number;
  total: number;
  totalPages: number;
  unreadCount: number;
  items: NotificationItem[];
}

export interface NotificationUnreadCount {
  unreadCount: number;
}

export interface NotificationReadAllResponse {
  updated: number;
}

export interface ScheduleNotifications {
  emailEnabled: boolean;
  events: ScheduleNotificationEvent[];
  emailAddress?: string | null;
  notifyLocale?: string | null;
}

export interface ScheduleNotificationsRequest {
  emailEnabled?: boolean | null;
  events?: ScheduleNotificationEvent[] | null;
  emailAddress?: string | null;
  notifyLocale?: string | null;
}
