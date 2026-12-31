package com.comraid.android.internal

import android.app.Activity
import android.os.Bundle
import com.comraid.android.ComRaid
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.models.ComRaidNotification

/**
 * Tap on a Local notification body or action: forget a tracked item, emit an open event without
 * remote attribution, then open the host. Cold start is recovered via [ComRaid.getInitialNotification].
 */
public class ComraidLocalOpenActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    EntryGuard.run(this, Operations.ENTRY_OPEN) {
      val tapIntent = intent ?: return@run
      val id = tapIntent.getStringExtra(ComraidScheduler.EXTRA_ID)
      if (id != null) {
        if (tapIntent.getBooleanExtra(LocalNotifications.EXTRA_TRACKED, false)) {
          LocalNotifications.remove(this, id)
        }
        val data = ComraidScheduler.dataPrefixKeys(tapIntent).associate { key ->
          key.removePrefix(ComraidScheduler.EXTRA_DATA_PREFIX) to tapIntent.getStringExtra(key).orEmpty()
        }
        val notification = ComRaidNotification(
          id = id,
          title = tapIntent.getStringExtra(ComraidScheduler.EXTRA_TITLE).orEmpty(),
          body = tapIntent.getStringExtra(ComraidScheduler.EXTRA_BODY).orEmpty(),
          data = data,
          actions = LocalNotificationCodec.decodeActionsJson(tapIntent.getStringExtra(LocalNotifications.EXTRA_ACTIONS))
        )
        val actionId = tapIntent.getStringExtra(ComraidNotificationOpenActivity.EXTRA_ACTION_ID)
        ComRaid.handleNotificationOpen(
          LocalNotifications.openPayload(notification),
          actionId,
          coldStart = false,
          ackContext = this
        )
        LocalNotifications.launchIntent(this, id, tapIntent)?.let { runCatching { startActivity(it) } }
      }
    }
    finish()
  }
}
