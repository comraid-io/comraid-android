package com.comraid.android.internal

import com.comraid.android.ComRaid
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.Operations
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Optional base [FirebaseMessagingService]. Host apps may declare this class (or a subclass)
 * in their manifest so FCM token rotation calls [com.comraid.android.ComRaid.onPushTokenRefresh]
 * and remote messages are displayed / ACK'd / forwarded to JS listeners.
 *
 * Display and ACK enqueue work from [SdkConfigStore] so they succeed even when the process
 * was started by FCM without a prior foreground [com.comraid.android.ComRaid.configure] call
 * in this process lifetime (configure must have run at least once previously to persist config).
 * React Native hosts get the same behaviour through this native service (ADR 0014).
 */
public open class ComraidMessagingService : FirebaseMessagingService() {
  @Suppress("OVERRIDE_DEPRECATION") // FCM token API, deprecated in firebase-messaging 26
  override fun onNewToken(token: String) {
    // A failure (offline, 5xx, not yet configured) must not be lost: keep a flag and retry later.
    EntryGuard.run(this, Operations.ENTRY_TOKEN) {
      TokenRefreshRetry.attempt(
        state = TokenRefreshState(this),
        refresh = { ComRaid.onPushTokenRefresh() },
        scheduleRetry = { TokenRefreshScheduler.schedule(this) },
        reporter = Diag.forContext(this)
      )
    }
  }

  /**
   * FCM threw away messages that were waiting for this phone: more than 100 were pending, or the
   * phone had not connected for over a month. Their notifications will never arrive, so record it:
   * those pushes stay Unconfirmed in the dashboard, and this says why.
   */
  override fun onDeletedMessages() {
    EntryGuard.run(this, Operations.ENTRY_MESSAGE) { FcmReceive.messagesDeleted(this) }
  }

  override fun onMessageReceived(message: RemoteMessage) {
    EntryGuard.run(this, Operations.ENTRY_MESSAGE) {
      FcmReceive.handle(
        context = this,
        data = message.data,
        notificationTitle = message.notification?.title,
        notificationBody = message.notification?.body,
        hasFcmNotificationBlock = message.notification != null,
        appInForeground = AppForeground.isInForeground(this)
      )
    }
  }
}
