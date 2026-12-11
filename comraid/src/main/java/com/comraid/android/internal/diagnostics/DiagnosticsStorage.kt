package com.comraid.android.internal.diagnostics

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

internal interface DiagnosticsKeyValueStore {
  fun get(key: String): String?
  fun set(key: String, value: String)
  fun remove(key: String)
}

/** SharedPreferences-backed; prefs are opened lazily so construction never throws. */
internal class PrefsDiagnosticsStore(context: Context) : DiagnosticsKeyValueStore {
  private val appContext = context.applicationContext ?: context
  private val prefs by lazy { appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

  override fun get(key: String): String? = prefs.getString(key, null)
  override fun set(key: String, value: String) {
    prefs.edit { putString(key, value) }
  }
  override fun remove(key: String) {
    prefs.edit { remove(key) }
  }

  private companion object {
    const val PREFS = "com.comraid.diagnostics"
  }
}

/**
 * Durable aggregate + pending-batch queue. All access goes through [LOCK], process-wide, so
 * a worker and the app process (same process) never interleave read-modify-write cycles.
 */
internal class DiagnosticsStorage(private val kv: DiagnosticsKeyValueStore) {

  fun <T> update(block: (DiagnosticsState) -> T): T = synchronized(LOCK) {
    val state = DiagnosticsState.fromJson(kv.get(KEY_STATE))
    val result = block(state)
    kv.set(KEY_STATE, state.toJson())
    result
  }

  fun <T> read(block: (DiagnosticsState) -> T): T = synchronized(LOCK) {
    block(DiagnosticsState.fromJson(kv.get(KEY_STATE)))
  }

  fun <T> withPending(block: (MutableList<PendingBatch>) -> T): T = synchronized(LOCK) {
    val list = loadPending().toMutableList()
    val result = block(list)
    savePending(list)
    result
  }

  /** Removes all stored diagnostics data (aggregate, rate state, queued batches). */
  fun wipe() = synchronized(LOCK) {
    kv.remove(KEY_STATE)
    kv.remove(KEY_PENDING)
  }

  fun hasPending(): Boolean = synchronized(LOCK) { loadPending().isNotEmpty() }

  private fun loadPending(): List<PendingBatch> {
    val raw = kv.get(KEY_PENDING) ?: return emptyList()
    return try {
      val a = JSONArray(raw)
      buildList {
        for (i in 0 until a.length()) {
          val o = a.optJSONObject(i) ?: continue
          val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
          val body = o.optString("body").takeIf { it.isNotBlank() } ?: continue
          add(PendingBatch(id, body, o.optLong("at"), o.optInt("tries"), o.optLong("next")))
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun savePending(list: List<PendingBatch>) {
    if (list.isEmpty()) {
      kv.remove(KEY_PENDING)
      return
    }
    val a = JSONArray()
    list.forEach {
      a.put(
        JSONObject().put("id", it.batchId).put("body", it.body).put("at", it.createdAt)
          .put("tries", it.attempts).put("next", it.nextAttemptAt)
      )
    }
    kv.set(KEY_PENDING, a.toString())
  }

  companion object {
    const val KEY_STATE = "state"
    const val KEY_PENDING = "pending"
    val LOCK = Any()
  }
}
