package com.comraid.android.internal

import android.content.Context
import com.comraid.android.internal.diagnostics.CorruptionReporter
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.CountdownStyle
import org.json.JSONArray
import org.json.JSONObject

/** A Local countdown or Pinned notification that is on screen, kept so it survives reboot. */
internal data class ShownNotification(
  val notification: ComRaidNotification,
  /** Set for a timer's running countdown. */
  val countdownEndsAt: Long?,
  val expiresAt: Long,
  val countdownStyle: CountdownStyle = CountdownStyle.TOP,
  /** A right-side countdown that has reached zero and is waiting to be dismissed. */
  val finished: Boolean = false,
  /** The push's payload when this is a pushed countdown, so a tap still counts as a push open. */
  val remoteData: Map<String, String>? = null
)

internal class ShownStore(private val blob: JsonBlobStore, reporter: DiagnosticsReporter = DiagnosticsReporter.NONE) {
  private val corruption = CorruptionReporter(reporter)

  constructor(context: Context) : this(PrefsJsonBlobStore(context, "comraid.shown", "shown"), Diag.forContext(context))

  fun all(): List<ShownNotification> = synchronized(LOCK) {
    val raw = blob.read() ?: return emptyList()
    runCatching {
      val array = JSONArray(raw)
      (0 until array.length()).map { decode(array.getJSONObject(it)) }
    }.getOrElse {
      // Unreadable stored data is discarded (the next write replaces it).
      corruption.parseFallback(raw)
      emptyList()
    }
  }

  fun get(id: String): ShownNotification? = all().firstOrNull { it.notification.id == id }

  fun put(shown: ShownNotification) = synchronized(LOCK) {
    write(all().filterNot { it.notification.id == shown.notification.id } + shown)
  }

  fun remove(id: String) = synchronized(LOCK) {
    write(all().filterNot { it.notification.id == id })
  }

  private fun write(entries: List<ShownNotification>) {
    val array = JSONArray()
    entries.forEach { array.put(encode(it)) }
    blob.write(array.toString())
  }

  private fun encode(shown: ShownNotification) = JSONObject().apply {
    val notification = shown.notification
    put("id", notification.id)
    put("title", notification.title)
    put("body", notification.body)
    put("channelId", notification.channelId)
    put("data", JSONObject(notification.data))
    put("pinned", notification.pinned)
    put("pinnedDurationMillis", notification.pinnedDurationMillis)
    put("actions", LocalNotificationCodec.encodeActions(notification.actions))
    put("sound", notification.sound)
    put("countdownEndsAt", shown.countdownEndsAt ?: JSONObject.NULL)
    put("expiresAt", shown.expiresAt)
    put("countdownStyle", shown.countdownStyle.name)
    put("finished", shown.finished)
    put("remoteData", shown.remoteData?.let { JSONObject(it) } ?: JSONObject.NULL)
  }

  private fun decode(value: JSONObject): ShownNotification {
    val dataObject = value.optJSONObject("data") ?: JSONObject()
    return ShownNotification(
      notification = ComRaidNotification(
        id = value.getString("id"),
        title = value.getString("title"),
        body = value.getString("body"),
        channelId = value.optString("channelId").takeIf { it.isNotBlank() && it != "null" },
        data = buildMap { dataObject.keys().forEach { put(it, dataObject.getString(it)) } },
        pinned = value.getBoolean("pinned"),
        pinnedDurationMillis = value.getLong("pinnedDurationMillis"),
        actions = LocalNotificationCodec.decodeActions(value.optJSONArray("actions")),
        sound = value.optString("sound").takeIf { it.isNotBlank() && it != "null" }
      ),
      countdownEndsAt = if (value.isNull("countdownEndsAt")) null else value.getLong("countdownEndsAt"),
      expiresAt = value.getLong("expiresAt"),
      countdownStyle = CountdownStyle.valueOf(value.optString("countdownStyle", CountdownStyle.TOP.name)),
      finished = value.optBoolean("finished", false),
      remoteData = value.optJSONObject("remoteData")?.let { remote -> buildMap { remote.keys().forEach { put(it, remote.getString(it)) } } }
    )
  }

  private companion object {
    /** Shared: ComRaid and the receivers each build their own store over the same preferences. */
    val LOCK = Any()
  }
}
