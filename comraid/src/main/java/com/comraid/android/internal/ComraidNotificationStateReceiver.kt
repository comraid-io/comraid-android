package com.comraid.android.internal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/** The user swiped a tracked Local notification away, or (below Android 8) a time limit passed. */
internal class ComraidNotificationStateReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    when (intent.action) {
      ACTION_DISMISSED -> intent.getStringExtra(ComraidScheduler.EXTRA_ID)?.let { ShownStore(context).remove(it) }
      ACTION_EXPIRE -> {
        val tag = intent.getStringExtra(EXTRA_TAG)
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
