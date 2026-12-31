package com.comraid.android.internal

import android.content.Context
import com.comraid.android.internal.diagnostics.CorruptionReporter
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidTimer
import com.comraid.android.models.CountdownStyle
import com.comraid.android.models.FallbackPolicy
import com.comraid.android.models.SchedulePrecision
import com.comraid.android.models.TimerState
import org.json.JSONArray
import org.json.JSONObject

internal class TimerStore(private val blob: JsonBlobStore, reporter: DiagnosticsReporter = DiagnosticsReporter.NONE) {
  private val corruption = CorruptionReporter(reporter)

  constructor(context: Context) : this(PrefsJsonBlobStore(context, PREFS_NAME, KEY), Diag.forContext(context))

  @Synchronized
  fun put(timer: ComRaidTimer) {
    val timers = all().associateByTo(linkedMapOf()) { it.id }
    timers[timer.id] = timer
    write(timers.values)
  }

  @Synchronized
  fun remove(id: String) {
    write(all().filterNot { it.id == id })
  }

  @Synchronized
  fun all(): List<ComRaidTimer> {
    val raw = blob.read() ?: return emptyList()
    return runCatching {
      val array = JSONArray(raw)
      (0 until array.length()).map { decode(array.getJSONObject(it)) }
    }.getOrElse {
      // Unreadable stored data is discarded (the next write replaces it).
      corruption.parseFallback(raw)
      emptyList()
    }
  }

  @Synchronized
  fun markCompleted(id: String) {
    val timers = all()
    val index = timers.indexOfFirst { it.id == id }
    if (index < 0) return
    val current = timers[index]
    if (current.state == TimerState.CANCELLED || current.state == TimerState.COMPLETED) return
    put(
      current.copy(
        state = TimerState.COMPLETED,
        targetAtMillis = null,
        remainingDurationMillis = 0L
      )
    )
  }

  private fun write(timers: Collection<ComRaidTimer>) {
    val array = JSONArray()
    timers.forEach { array.put(encode(it)) }
    blob.write(array.toString())
  }

  private fun encode(timer: ComRaidTimer) = JSONObject().apply {
    put("id", timer.id)
    put("title", timer.notification.title)
    put("body", timer.notification.body)
    put("channelId", timer.notification.channelId)
    put("data", JSONObject(timer.notification.data))
    put("pinned", timer.notification.pinned)
    put("pinnedDurationMillis", timer.notification.pinnedDurationMillis)
    put("actions", LocalNotificationCodec.encodeActions(timer.notification.actions))
    put("sound", timer.notification.sound)
    put("state", timer.state.name)
    put("targetAtMillis", timer.targetAtMillis ?: JSONObject.NULL)
    put("remainingDurationMillis", timer.remainingDurationMillis)
    put("precision", timer.precision.name)
    put("fallbackPolicy", timer.fallbackPolicy.name)
    put("showCountdown", timer.showCountdown)
    put("countdownStyle", timer.countdownStyle.name)
  }

  private fun decode(value: JSONObject): ComRaidTimer {
    val dataObject = value.optJSONObject("data") ?: JSONObject()
    val data = buildMap {
      dataObject.keys().forEach { key -> put(key, dataObject.getString(key)) }
    }
    val target = if (value.isNull("targetAtMillis")) null else value.getLong("targetAtMillis")
    return ComRaidTimer(
      id = value.getString("id"),
      notification = ComRaidNotification(
        id = value.getString("id"),
        title = value.getString("title"),
        body = value.getString("body"),
        channelId = value.optString("channelId").takeIf { it.isNotBlank() && it != "null" },
        data = data,
        pinned = value.optBoolean("pinned", false),
        pinnedDurationMillis = value.optLong(
          "pinnedDurationMillis",
          ComRaidNotification.DEFAULT_PINNED_DURATION_MILLIS
        ),
        actions = LocalNotificationCodec.decodeActions(value.optJSONArray("actions")),
        sound = value.optString("sound").takeIf { it.isNotBlank() && it != "null" }
      ),
      state = TimerState.valueOf(value.getString("state")),
      targetAtMillis = target,
      remainingDurationMillis = value.getLong("remainingDurationMillis"),
      precision = SchedulePrecision.valueOf(value.optString("precision", SchedulePrecision.INEXACT.name)),
      fallbackPolicy = FallbackPolicy.valueOf(value.optString("fallbackPolicy", FallbackPolicy.FAIL.name)),
      showCountdown = value.optBoolean("showCountdown", false),
      countdownStyle = CountdownStyle.valueOf(value.optString("countdownStyle", CountdownStyle.TOP.name))
    )
  }

  private companion object {
    const val KEY = "timers"
    const val PREFS_NAME = "comraid.timers"
  }
}

/** True when the timer's countdown stays on screen at zero instead of being replaced. */
internal val ComRaidTimer.restsAtZero: Boolean
  get() = showCountdown && countdownStyle == CountdownStyle.RIGHT_SIDE
