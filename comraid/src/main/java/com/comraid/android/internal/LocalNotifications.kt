package com.comraid.android.internal

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.comraid.android.ComRaidConfiguration
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.CountdownStyle

/**
 * Posts and removes Local notifications, tagged with their id. A running countdown has its own
 * notification id: Android's timeout for it must not also remove the finished notification.
 */
internal object LocalNotifications {
  private const val DUE_ID = 0
  private const val COUNTDOWN_ID = 1

  /** The system's time limit can fire a moment before the end time. */
  private const val EARLY_TOLERANCE_MILLIS = 1_000L
  private const val NO_LIMIT = Long.MAX_VALUE

  /** A scheduled notification or finished timer: replaces the timer's countdown if one is showing. */
  fun showDue(context: Context, notification: ComRaidNotification, channelId: String, smallIcon: Int, now: Long) {
    val shown = if (notification.pinned) {
      ShownNotification(notification, countdownEndsAt = null, expiresAt = now + notification.pinnedDurationMillis)
    } else {
      null
    }
    ShownStore(context).remove(notification.id)
    NotificationOptions.cancel(context, notification.id, COUNTDOWN_ID)
    post(context, notification, shown, channelId, smallIcon, now, silent = false)
  }

  /** A running timer's countdown. Its end replaces any pinned limit. */
  fun showCountdown(
    context: Context,
    configuration: ComRaidConfiguration,
    notification: ComRaidNotification,
    endsAt: Long,
    now: Long,
    style: CountdownStyle
  ) {
    NotificationChannels.ensureDefault(context, configuration)
    remove(context, notification.id)
    post(
      context,
      notification,
      ShownNotification(notification, countdownEndsAt = endsAt, expiresAt = endsAt, countdownStyle = style),
      notification.channelId ?: configuration.defaultChannelId,
      configuration.smallIconResourceId,
      now,
      silent = true
    )
  }

  /**
   * Redraws a right-side countdown that has reached zero so that it rests at 00:00. Returns false
   * when [id] is not such a countdown: not shown, another style, still running or already finished.
   * Works in a process that has not configured the SDK.
   */
  fun finishCountdown(context: Context, id: String, now: Long): Boolean {
    val shown = ShownStore(context).get(id) ?: return false
    val endsAt = shown.countdownEndsAt ?: return false
    if (shown.countdownStyle != CountdownStyle.RIGHT_SIDE || shown.finished || now < endsAt - EARLY_TOLERANCE_MILLIS) return false
    val configuration = SdkConfigStore(context).load()
    val channelId = shown.notification.channelId ?: configuration?.defaultChannelId ?: return false
    val icon = configuration?.smallIconResourceId ?: return false
    post(
      context,
      shown.notification,
      shown.copy(finished = true, expiresAt = limitAfterZero(shown.notification, now)),
      channelId,
      icon,
      now,
      silent = true
    )
    TimerStore(context).markCompleted(id)
    ScheduleStore(context).remove(id)
    return true
  }

  /** A pinned notification cannot be swiped away before Android 14, so it must never be left without a limit. */
  private fun limitAfterZero(notification: ComRaidNotification, now: Long): Long =
    if (notification.pinned) now + notification.pinnedDurationMillis else NO_LIMIT

  /** Removes the notification only if it is a running timer's countdown. */
  fun removeCountdown(context: Context, id: String) {
    if (ShownStore(context).get(id)?.countdownEndsAt != null) remove(context, id)
  }

  fun remove(context: Context, id: String) {
    ShownStore(context).remove(id)
    NotificationOptions.cancel(context, id, DUE_ID)
    NotificationOptions.cancel(context, id, COUNTDOWN_ID)
  }

  /** Re-posts countdowns and Pinned notifications after a reboot. Dismissed ones are not in the store. */
  fun restore(context: Context, configuration: ComRaidConfiguration, now: Long) {
    ShownStore(context).all().forEach { shown ->
      if (finishCountdown(context, shown.notification.id, now)) return@forEach
      if (shown.expiresAt <= now) {
        remove(context, shown.notification.id)
      } else {
        NotificationChannels.ensureDefault(context, configuration)
        post(
          context,
          shown.notification,
          shown,
          shown.notification.channelId ?: configuration.defaultChannelId,
          configuration.smallIconResourceId,
          now,
          silent = true
        )
      }
    }
  }

  /** The intent a tap opens the host with. */
  fun launchIntent(context: Context, id: String, extras: Intent): Intent? =
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
      data = uri("notification", id)
      putExtra(ComraidScheduler.EXTRA_ID, id)
      ComraidScheduler.dataPrefixKeys(extras).forEach { key -> putExtra(key, extras.getStringExtra(key)) }
    }

  private fun post(
    context: Context,
    notification: ComRaidNotification,
    shown: ShownNotification?,
    channelId: String,
    smallIcon: Int,
    now: Long,
    silent: Boolean
  ) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      return
    }
    val id = notification.id
    val builder = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(smallIcon)
      .setContentTitle(notification.title)
      .setContentText(notification.body)
      .setAutoCancel(true)
      .setPriority(NotificationCompat.PRIORITY_DEFAULT)
      .setContentIntent(
        shown?.remoteData?.let {
          remoteContentIntent(context, id, it)
        } ?: contentIntent(context, notification, tracked = shown != null)
      )
    if (silent) builder.setSilent(true)
    shown?.remoteData?.let { data ->
      // A pushed countdown keeps its push identity: removable by Delivery, with its action buttons.
      builder.addExtras(Bundle().apply { putString(RemoteNotificationDisplay.EXTRA_DELIVERY_ID, id) })
      RemoteNotificationDisplay.addActions(context, builder, data, notification.pinned, id, COUNTDOWN_ID)
    }
    val sideEndsAt = shown?.takeIf { it.countdownStyle == CountdownStyle.RIGHT_SIDE }?.countdownEndsAt
    // A finished countdown waits for the user, unless it is pinned and so still has a time limit.
    val expiresAt = shown?.expiresAt?.takeUnless { it == NO_LIMIT }
    if (shown != null) {
      // The header chronometer belongs to the top style only.
      NotificationOptions.apply(builder, notification.pinned, shown.countdownEndsAt.takeIf { sideEndsAt == null }, expiresAt, now)
      if (sideEndsAt != null) {
        SideCountdownLayout.apply(context, builder, notification, sideEndsAt, shown.finished, now)
      }
      // A swipe must forget it, so that a reboot does not bring it back.
      builder.setDeleteIntent(dismissIntent(context, id))
      ShownStore(context).put(shown)
    }
    val notificationId = if (shown?.countdownEndsAt != null) COUNTDOWN_ID else DUE_ID
    NotificationManagerCompat.from(context).notify(id, notificationId, builder.build())
    NotificationOptions.armExpiry(context, id, notificationId, expiresAt)
  }

  /** Swiping the notification, or its time limit passing, tells the receiver. */
  fun dismissIntent(context: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
    context,
    0,
    Intent(context, ComraidNotificationStateReceiver::class.java)
      .setAction(ComraidNotificationStateReceiver.ACTION_DISMISSED)
      .setData(uri("dismissed", id))
      .putExtra(ComraidScheduler.EXTRA_ID, id),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
  )

  /** The tap of a pushed countdown opens the app like any other push (opened ACK, deep link). */
  private fun remoteContentIntent(context: Context, id: String, data: Map<String, String>): PendingIntent = PendingIntent.getActivity(
    context,
    id.hashCode() and Int.MAX_VALUE,
    ComraidNotificationOpenActivity.contentIntent(context, data),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
  )

  private fun contentIntent(context: Context, notification: ComRaidNotification, tracked: Boolean): PendingIntent? {
    val id = notification.id
    val extras = Intent()
    notification.data.forEach { (key, value) -> extras.putExtra("${ComraidScheduler.EXTRA_DATA_PREFIX}$key", value) }
    // A tracked notification goes through a trampoline so the tap forgets it.
    val intent = if (tracked) {
      Intent(context, ComraidLocalOpenActivity::class.java)
        .setData(uri("local-open", id))
        .putExtra(ComraidScheduler.EXTRA_ID, id)
        .putExtras(extras)
    } else {
      launchIntent(context, id, extras) ?: return null
    }
    return PendingIntent.getActivity(
      context,
      id.hashCode() and Int.MAX_VALUE,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }

  private fun uri(authority: String, id: String) = Uri.Builder().scheme(ComraidScheduler.SCHEME).authority(authority).appendPath(id).build()
}
