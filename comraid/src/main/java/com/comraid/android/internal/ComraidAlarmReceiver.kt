package com.comraid.android.internal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.comraid.android.ComRaidNotification

internal class ComraidAlarmReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getStringExtra(ComraidScheduler.EXTRA_ID) ?: return
    val title = intent.getStringExtra(ComraidScheduler.EXTRA_TITLE) ?: return
    val body = intent.getStringExtra(ComraidScheduler.EXTRA_BODY) ?: ""
    val channelId = intent.getStringExtra(ComraidScheduler.EXTRA_CHANNEL_ID) ?: return
    val icon = intent.getIntExtra(ComraidScheduler.EXTRA_SMALL_ICON, 0)
    if (icon == 0) return
    val data = ComraidScheduler.dataPrefixKeys(intent).associate { key ->
      key.removePrefix(ComraidScheduler.EXTRA_DATA_PREFIX) to intent.getStringExtra(key).orEmpty()
    }
    val notification = ComRaidNotification(
      id = id,
      title = title,
      body = body,
      channelId = channelId,
      data = data,
      pinned = intent.getBooleanExtra(ComraidScheduler.EXTRA_PINNED, false),
      pinnedDurationMillis = intent.getLongExtra(
        ComraidScheduler.EXTRA_PINNED_DURATION,
        ComRaidNotification.DEFAULT_PINNED_DURATION_MILLIS,
      ),
    )
    LocalNotifications.showDue(context, notification, channelId, icon, System.currentTimeMillis())
    val appContext = context.applicationContext
    ScheduleStore(appContext).remove(id)
    TimerStore(appContext).markCompleted(id)
  }
}
