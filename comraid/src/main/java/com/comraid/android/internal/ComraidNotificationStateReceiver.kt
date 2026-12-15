package com.comraid.android.internal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.comraid.android.internal.diagnostics.Operations

/** A tracked Local notification was swiped away, or its time limit passed. */
internal class ComraidNotificationStateReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    EntryGuard.run(context, Operations.ENTRY_DISMISS) { handle(context, intent) }
  }

  private fun handle(context: Context, intent: Intent) {
    when (intent.action) {
      // The system also sends this when a time limit removes a notification, which is how a
      // right-side countdown is told, on time and without an alarm, that it has reached zero.
      ACTION_DISMISSED -> intent.getStringExtra(ComraidScheduler.EXTRA_ID)?.let { id ->
        if (!LocalNotifications.finishCountdown(context, id, System.currentTimeMillis())) ShownStore(context).remove(id)
      }

      ACTION_EXPIRE -> {
        val tag = intent.getStringExtra(EXTRA_TAG)
        if (tag != null && LocalNotifications.finishCountdown(context, tag, System.currentTimeMillis())) return
        NotificationManagerCompat.from(context).cancel(tag, intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0))
        if (tag != null) ShownStore(context).remove(tag)
      }
    }
  }

  companion object {
    const val ACTION_DISMISSED = "com.comraid.notification.DISMISSED"
    const val ACTION_EXPIRE = "com.comraid.notification.EXPIRE"
    const val EXTRA_TAG = "com.comraid.notification.tag"
    const val EXTRA_NOTIFICATION_ID = "com.comraid.notification.id"
  }
}
