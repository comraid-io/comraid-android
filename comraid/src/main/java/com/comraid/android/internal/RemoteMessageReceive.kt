package com.comraid.android.internal

import android.content.Context
import com.comraid.android.ComRaid
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.Operations

/**
 * Shared FCM receive path used by [ComraidMessagingService].
 *
 * Runs from a process that may have been started only for FCM (background / swiped closed):
 * config and ACK queue come from [BackgroundAckHelpers], not a foreground [ComRaid] singleton.
 */
internal object RemoteMessageReceive {
  fun handle(
    context: Context,
    helpers: BackgroundAckHelpers,
    data: Map<String, String>,
    hasFcmNotificationBlock: Boolean,
    appInForeground: Boolean,
  ) {
    // Reported once per message: push_receive covers the hand-off (durable ACK + listeners),
    // push_display covers drawing the notification, so one failure is never counted twice.
    val reporter = Diag.forContext(context)
    try {
      helpers.queue.enqueueFromPayload(AckKind.DELIVERED, data)

      // Delivered ≠ opened: never auto-ACK opened on receive (ADR 0006).
      ComRaid.notifyMessageReceived(data, appInForeground = appInForeground)
    } catch (e: Exception) {
      reporter.throwable(Operations.PUSH_RECEIVE, e)
      throw e
    }
    reporter.success(Operations.PUSH_RECEIVE)

    val shouldDisplay = RemoteDisplayPolicy.shouldAutoDisplay(
      data = data,
      hasFcmNotificationBlock = hasFcmNotificationBlock,
      appInForeground = appInForeground,
      displayForegroundNotifications = helpers.configuration.displayForegroundNotifications,
    )
    if (shouldDisplay) {
      NotificationChannels.ensureDefault(context, helpers.configuration)
      RemoteNotificationDisplay.show(context, helpers.configuration, data)
    }

    // Never block onMessageReceived on network I/O (FCM kills the service after ~20s); the ACK
    // is already durable above, and enqueue scheduled WorkManager as a fallback.
    helpers.queue.flushAsync()
  }
}
