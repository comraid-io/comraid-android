package com.comraid.android.internal

import android.content.Context
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.ErrorClassifier
import com.comraid.android.internal.diagnostics.Operations

/**
 * What [ComraidMessagingService] does for every FCM message. It takes plain data (no Firebase types)
 * so it can be tested; Firebase is the host app's dependency, not the SDK's.
 */
internal object FcmReceive {
  /** FCM dropped messages that were waiting for this phone. They never arrive, so record that. */
  fun messagesDeleted(context: Context) {
    Diag.forContext(context).failure(Operations.PUSH_DELETED, ErrorClassifier.MESSAGES_DELETED)
  }

  fun handle(
    context: Context,
    data: Map<String, String>,
    notificationTitle: String?,
    notificationBody: String?,
    hasFcmNotificationBlock: Boolean,
    appInForeground: Boolean
  ) {
    // A Live activity is drawn as a live update: no host listener event, no Delivery to ACK.
    if (LiveUpdateReceive.handleFcmData(context, data)) return

    // Works in a process FCM started with no configure(): the reporter needs only a Context.
    val reporter = Diag.forContext(context)
    val payload = try {
      PushPayload.fromFcmData(
        data = data,
        notificationTitle = notificationTitle,
        notificationBody = notificationBody
      )
    } catch (e: Exception) {
      reporter.throwable(Operations.PUSH_RECEIVE, e)
      throw e
    }
    val helpers = try {
      BackgroundAckHelpers.from(context)
    } catch (e: Exception) {
      reporter.throwable(Operations.PUSH_RECEIVE, e)
      throw e
    }
    if (helpers == null) {
      // No persisted configuration: the SDK cannot ACK or display this message.
      reporter.failure(Operations.PUSH_RECEIVE, ErrorClassifier.INVALID_STATE)
      return
    }
    RemoteMessageReceive.handle(
      context = context,
      helpers = helpers,
      data = payload,
      hasFcmNotificationBlock = hasFcmNotificationBlock,
      appInForeground = appInForeground
    )
  }
}
