package com.comraid.android.internal

import android.content.Context
import com.comraid.android.internal.diagnostics.CorruptionReporter
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.FallbackPolicy
import com.comraid.android.models.SchedulePrecision
import org.json.JSONArray
import org.json.JSONObject

internal class ScheduleStore(private val blob: JsonBlobStore, reporter: DiagnosticsReporter = DiagnosticsReporter.NONE) {
  private val corruption = CorruptionReporter(reporter)

  constructor(context: Context) : this(PrefsJsonBlobStore(context, PREFS_NAME, KEY), Diag.forContext(context))

  @Synchronized
  fun put(request: ComRaidScheduleRequest) {
    val schedules = all().associateByTo(linkedMapOf()) { it.notification.id }
    schedules[request.notification.id] = request
    write(schedules.values)
  }

  @Synchronized
  fun remove(id: String) {
    write(all().filterNot { it.notification.id == id })
  }

  @Synchronized
  fun all(): List<ComRaidScheduleRequest> {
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

  private fun write(requests: Collection<ComRaidScheduleRequest>) {
    val array = JSONArray()
    requests.forEach { array.put(encode(it)) }
    blob.write(array.toString())
  }

  private fun encode(request: ComRaidScheduleRequest) = JSONObject().apply {
    put("id", request.notification.id)
    put("title", request.notification.title)
    put("body", request.notification.body)
    put("channelId", request.notification.channelId)
    put("data", JSONObject(request.notification.data))
    put("pinned", request.notification.pinned)
    put("pinnedDurationMillis", request.notification.pinnedDurationMillis)
    put("actions", LocalNotificationCodec.encodeActions(request.notification.actions))
    put("sound", request.notification.sound)
    put("triggerAtMillis", request.triggerAtMillis)
    put("precision", request.precision.name)
    put("fallbackPolicy", request.fallbackPolicy.name)
  }

  private fun decode(value: JSONObject): ComRaidScheduleRequest {
    val dataObject = value.optJSONObject("data") ?: JSONObject()
    val data = buildMap {
      dataObject.keys().forEach { key -> put(key, dataObject.getString(key)) }
    }
    return ComRaidScheduleRequest(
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
      triggerAtMillis = value.getLong("triggerAtMillis"),
      precision = SchedulePrecision.valueOf(value.getString("precision")),
      fallbackPolicy = FallbackPolicy.valueOf(value.getString("fallbackPolicy"))
    )
  }

  private companion object {
    const val KEY = "pending"
    const val PREFS_NAME = "comraid.schedules"
  }
}
