package io.github.nabehhq.nabeh.notification;

import org.jspecify.annotations.Nullable;

/**
 * Starter-internal outbound delivery channel for scheduled report notifications (D7).
 */
public interface NotificationChannel {

    String EMAIL_CHANNEL_ID = "email";

    String channelId();

    DeliveryResult send(String recipient, ScheduleNotificationEvent event);

    enum Status {
        SENT, RETRYABLE_FAILURE, PERMANENT_FAILURE
    }

    record DeliveryResult(Status status, @Nullable String errorCode, @Nullable String errorMessage) {

        public static DeliveryResult sent() {
            return new DeliveryResult(Status.SENT, null, null);
        }

        public static DeliveryResult retryable(String errorCode, @Nullable String errorMessage) {
            return new DeliveryResult(Status.RETRYABLE_FAILURE, errorCode, errorMessage);
        }

        public static DeliveryResult permanent(String errorCode, @Nullable String errorMessage) {
            return new DeliveryResult(Status.PERMANENT_FAILURE, errorCode, errorMessage);
        }
    }
}
