package com.comraid.android.internal

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.comraid.android.ComRaidConfiguration
import com.comraid.android.models.ComRaidException
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import com.comraid.android.models.FallbackPolicy
import com.comraid.android.models.SchedulePrecision

internal class ComraidScheduler(private val context: Context) : NotificationScheduler {
  private val alarmManager = context.getSystemService(AlarmManager::class.java)

  @SuppressLint("MissingPermission") // exact alarms are guarded by canScheduleExactAlarms()
  override fun schedule(request: ComRaidScheduleRequest, configuration: ComRaidConfiguration): ComRaidScheduleResult {
    val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
    val appliedPrecision: SchedulePrecision
    val fallbackReason: String?
    if (request.precision == SchedulePrecision.EXACT && !canExact) {
      if (request.fallbackPolicy == FallbackPolicy.FAIL) throw ComRaidException.ExactAlarmUnavailable()
      appliedPrecision = SchedulePrecision.INEXACT
      fallbackReason = "Exact alarm access is unavailable; scheduled as inexact"
    } else {
      appliedPrecision = request.precision
      fallbackReason = null
    }

    val intent = alarmIntent(request, configuration)
    if (appliedPrecision == SchedulePrecision.EXACT) {
      alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, request.triggerAtMillis, intent)
    } else {
      alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, request.triggerAtMillis, intent)
    }
    return ComRaidScheduleResult(
      id = request.notification.id,
      requestedPrecision = request.precision,
      appliedPrecision = appliedPrecision,
      triggerAtMillis = request.triggerAtMillis,
      fallbackReason = fallbackReason
    )
  }

  override fun cancel(id: String) {
    val intent = PendingIntent.getBroadcast(
      context,
      requestCode(id),
      Intent(context, ComraidAlarmReceiver::class.java).setData(uri(id)),
      PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    ) ?: return
    alarmManager.cancel(intent)
    intent.cancel()
  }

  private fun alarmIntent(request: ComRaidScheduleRequest, configuration: ComRaidConfiguration): PendingIntent {
    val notification = request.notification
    val intent = Intent(context, ComraidAlarmReceiver::class.java)
      .setData(uri(notification.id))
      .putExtra(EXTRA_ID, notification.id)
      .putExtra(EXTRA_TITLE, notification.title)
      .putExtra(EXTRA_BODY, notification.body)
      .putExtra(EXTRA_CHANNEL_ID, notification.channelId ?: configuration.defaultChannelId)
      .putExtra(EXTRA_SMALL_ICON, configuration.smallIconResourceId)
      .putExtra(EXTRA_PINNED, notification.pinned)
      .putExtra(EXTRA_PINNED_DURATION, notification.pinnedDurationMillis)
    notification.sound?.takeIf { it.isNotBlank() }?.let { intent.putExtra(EXTRA_SOUND, it) }
    LocalNotificationCodec.encodeActionsJson(notification.actions)?.let { intent.putExtra(EXTRA_ACTIONS, it) }
    notification.data.forEach { (key, value) -> intent.putExtra("$EXTRA_DATA_PREFIX$key", value) }
    return PendingIntent.getBroadcast(
      context,
      requestCode(notification.id),
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }

  private fun uri(id: String) = Uri.Builder().scheme(SCHEME).authority("schedule").appendPath(id).build()

  private fun requestCode(id: String) = id.hashCode() and Int.MAX_VALUE

  internal companion object {
    const val SCHEME = "comraid"

    const val EXTRA_ID = "comraid.id"
    const val EXTRA_TITLE = "comraid.title"
    const val EXTRA_BODY = "comraid.body"
    const val EXTRA_CHANNEL_ID = "comraid.channelId"
    const val EXTRA_SMALL_ICON = "comraid.smallIcon"
    const val EXTRA_DATA_PREFIX = "comraid.data."
    const val EXTRA_PINNED = "comraid.pinned"
    const val EXTRA_PINNED_DURATION = "comraid.pinnedDurationMillis"
    const val EXTRA_SOUND = "comraid.sound"
    const val EXTRA_ACTIONS = "comraid.actions"

    fun dataPrefixKeys(intent: Intent): List<String> {
      val keys = intent.extras?.keySet().orEmpty()
      return keys.filter { it.startsWith(EXTRA_DATA_PREFIX) }
    }
  }
}
