package com.comraid.android.internal.diagnostics

import org.json.JSONArray
import org.json.JSONObject

internal data class Dims(
  val sdkVersion: String,
  val androidVersion: String,
  val manufacturer: String,
  val model: String,
  val appVersion: String
) {
  fun key(): String = "$sdkVersion|$androidVersion|$manufacturer|$model|$appVersion"

  fun toJson(): JSONObject = JSONObject()
    .put("sdk_version", sdkVersion)
    .put("android_version", androidVersion)
    .put("manufacturer", manufacturer)
    .put("model", model)
    .put("app_version", appVersion)

  companion object {
    /** Re-scrubs on read so tampered / stale persisted values cannot reach the wire. */
    fun fromJson(o: JSONObject?): Dims = Scrubber.dims(
      Dims(
        sdkVersion = o?.optString("sdk_version").orEmpty(),
        androidVersion = o?.optString("android_version").orEmpty(),
        manufacturer = o?.optString("manufacturer").orEmpty(),
        model = o?.optString("model").orEmpty(),
        appVersion = o?.optString("app_version").orEmpty()
      )
    )
  }
}

internal class CounterEntry(
  val operation: String,
  val windowStart: Long,
  val dims: Dims,
  var attempts: Long = 0,
  var successes: Long = 0,
  var failures: Long = 0
) {
  fun key(): String = "$operation|$windowStart|${dims.key()}"
}

internal class FailureEntry(
  val operation: String,
  val errorClass: String,
  val httpStatus: Int?,
  val dims: Dims,
  var firstSeen: Long,
  var lastSeen: Long,
  var count: Long
) {
  fun key(): String = "$operation|$errorClass|${httpStatus ?: ""}|${dims.key()}"
}

/** Persisted aggregate. Mutated only under [DiagnosticsStorage]'s lock. */
internal class DiagnosticsState {
  val counters = LinkedHashMap<String, CounterEntry>()
  val failures = LinkedHashMap<String, FailureEntry>()
  var rateDay: Long = -1
  var recordsToday: Int = 0
  var batchesToday: Int = 0
  var lastScheduleAt: Long = 0

  fun isEmpty(): Boolean = counters.isEmpty() && failures.isEmpty()

  fun rollDay(day: Long) {
    if (rateDay != day) {
      rateDay = day
      recordsToday = 0
      batchesToday = 0
    }
  }

  fun toJson(): String {
    val c = JSONArray()
    counters.values.forEach {
      c.put(
        JSONObject().put("op", it.operation).put("w", it.windowStart).put("a", it.attempts)
          .put("s", it.successes).put("f", it.failures).put("d", it.dims.toJson())
      )
    }
    val f = JSONArray()
    failures.values.forEach {
      val o = JSONObject().put("op", it.operation).put("ec", it.errorClass)
        .put("fs", it.firstSeen).put("ls", it.lastSeen).put("n", it.count).put("d", it.dims.toJson())
      if (it.httpStatus != null) o.put("st", it.httpStatus)
      f.put(o)
    }
    return JSONObject().put("v", 1).put("counters", c).put("failures", f)
      .put("day", rateDay).put("records", recordsToday).put("batches", batchesToday)
      .put("sched", lastScheduleAt).toString()
  }

  companion object {
    fun fromJson(raw: String?): DiagnosticsState {
      val state = DiagnosticsState()
      if (raw == null) return state
      try {
        val root = JSONObject(raw)
        val c = root.optJSONArray("counters") ?: JSONArray()
        for (i in 0 until c.length()) {
          val o = c.optJSONObject(i) ?: continue
          val op = Scrubber.operation(o.optString("op")) ?: continue
          val e = CounterEntry(
            op,
            o.optLong("w"),
            Dims.fromJson(o.optJSONObject("d")),
            Scrubber.count(o.optLong("a")),
            Scrubber.count(o.optLong("s")),
            Scrubber.count(o.optLong("f"))
          )
          state.counters[e.key()] = e
        }
        val f = root.optJSONArray("failures") ?: JSONArray()
        for (i in 0 until f.length()) {
          val o = f.optJSONObject(i) ?: continue
          val op = Scrubber.operation(o.optString("op")) ?: continue
          val e = FailureEntry(
            op,
            Scrubber.errorClass(o.optString("ec")),
            if (o.has("st")) Scrubber.httpStatus(o.optInt("st")) else null,
            Dims.fromJson(o.optJSONObject("d")),
            o.optLong("fs"),
            o.optLong("ls"),
            Scrubber.count(o.optLong("n"))
          )
          state.failures[e.key()] = e
        }
        state.rateDay = root.optLong("day", -1)
        state.recordsToday = root.optInt("records")
        state.batchesToday = root.optInt("batches")
        state.lastScheduleAt = root.optLong("sched")
      } catch (_: Exception) {
        return DiagnosticsState()
      }
      return state
    }
  }
}

internal class PendingBatch(val batchId: String, val body: String, val createdAt: Long, val attempts: Int = 0, val nextAttemptAt: Long = 0)
