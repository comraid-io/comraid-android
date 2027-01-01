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
    appInForeground: Boolean
  ) {
    // Reported once per message: push_receive covers the hand-off (durable ACK + listeners),
    // push_display covers drawing the notification, so one failure is never counted twice.
    val reporter = Diag.forContext(context)
    // Read before the handlers run: one that adds or removes a handler only affects the next push.
    val hasForegroundHandler = ComRaid.hasForegroundHandler()
    try {
      // Delivered ≠ opened: never auto-ACK opened on receive (ADR 0006).
      ComRaid.notifyMessageReceived(data, appInForeground = appInForeground)
    } catch (e: Exception) {
      reporter.throwable(Operations.PUSH_RECEIVE, e)
      throw e
    }

    val shouldDisplay = RemoteDisplayPolicy.shouldAutoDisplay(
      data = data,
      hasFcmNotificationBlock = hasFcmNotificationBlock,
      appInForeground = appInForeground,
      displayForegroundNotifications = helpers.configuration.displayForegroundNotifications,
      hasForegroundHandler = hasForegroundHandler
    )
    // Draw first, then report: delivered means a person could see it. A push that cannot be drawn
    // (notifications off, channel switched off) is not reported delivered. One that is deliberately
    // not drawn here (Data-only, an ended countdown, drawn by the system) still is: the device has it.
    val outcome = if (shouldDisplay) {
      NotificationChannels.ensureDefault(context, helpers.configuration)
      RemoteNotificationDisplay.showNow(context, helpers.configuration, data)
    } else {
      RemoteNotificationDisplay.Outcome.SKIPPED
    }
    try {
      if (outcome != RemoteNotificationDisplay.Outcome.BLOCKED) {
        // Saved on the device straight away; the network send below can take its time.
        helpers.queue.enqueueFromPayload(AckKind.DELIVERED, data)
      }
    } catch (e: Exception) {
      reporter.throwable(Operations.PUSH_RECEIVE, e)
      throw e
    }
    reporter.success(Operations.PUSH_RECEIVE)

    // Never block onMessageReceived on network I/O (FCM kills the service after ~20s); the ACK
    // is already durable above, and enqueue scheduled WorkManager as a fallback.
    helpers.queue.flushAsync()
  }
}
