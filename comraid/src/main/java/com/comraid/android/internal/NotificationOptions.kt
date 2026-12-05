package com.comraid.android.internal

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Countdown and Pinned options, shared by pushes and Local notifications (ADR 0020). */
internal object NotificationOptions {
  fun apply(
    builder: NotificationCompat.Builder,
    pinned: Boolean,
    countdownEndsAt: Long?,
    expiresAt: Long?,
    now: Long,
  ) {
    if (pinned) builder.setOngoing(true)
    // A chronometer can only count down from Android 7; below that the notification is static.
    if (countdownEndsAt != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      builder
        .setWhen(countdownEndsAt)
        .setShowWhen(true)
        .setUsesChronometer(true)
        .setChronometerCountDown(true)
    }
    // Honoured from Android 8; [armExpiry] covers older versions.
    if (expiresAt != null) builder.setTimeoutAfter(maxOf(1L, expiresAt - now))
  }

  /**
   * Below Android 8 an alarm removes the notification at [expiresAt]. Call after every post: a null
   * [expiresAt] drops the alarm left by an earlier notification under the same tag and id.
   */
  fun armExpiry(context: Context, tag: String?, id: Int, expiresAt: Long?) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return
    val alarms = context.getSystemService(AlarmManager::class.java) ?: return
    val intent = Intent(context, ComraidNotificationStateReceiver::class.java)
      .setAction(ComraidNotificationStateReceiver.ACTION_EXPIRE)
      .setData(
        Uri.Builder().scheme(ComraidScheduler.SCHEME).authority("expire")
          .appendPath(id.toString()).appendQueryParameter("tag", tag.orEmpty()).build(),
      )
      .putExtra(ComraidNotificationStateReceiver.EXTRA_TAG, tag)
      .putExtra(ComraidNotificationStateReceiver.EXTRA_NOTIFICATION_ID, id)
    val pending = PendingIntent.getBroadcast(
      context,
      0,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    if (expiresAt == null) alarms.cancel(pending) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, expiresAt, pending)
  }

  fun cancel(context: Context, tag: String?, id: Int) {
    NotificationManagerCompat.from(context).cancel(tag, id)
    armExpiry(context, tag, id, null)
  }
}
