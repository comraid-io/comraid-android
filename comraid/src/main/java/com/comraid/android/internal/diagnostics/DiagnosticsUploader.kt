package com.comraid.android.internal.diagnostics

import android.content.Context
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.SdkConfigStore
import com.comraid.android.internal.SdkVersion
import com.comraid.android.internal.UrlConnectionHttpTransport
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.min
import kotlin.math.pow

/** Where and as whom to send. Integration point: the wiring wave may supply its own. */
internal class DiagnosticsEndpoint(val appId: String, val transport: HttpTransport)

internal enum class FlushStatus { NOTHING_TO_SEND, DONE, RETRY_LATER }

/**
 * Seals the aggregate into persisted batches and uploads them to `POST /mobile/diagnostics`.
 * Consent / master switch are re-checked immediately before every request.
 */
internal class DiagnosticsUploader(
  private val settings: DiagnosticsSettings,
  private val storage: DiagnosticsStorage,
  private val endpointProvider: () -> DiagnosticsEndpoint?,
  private val sdkVersion: String = SdkVersion.VALUE,
  private val clock: () -> Long = { System.currentTimeMillis() },
  private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {

  fun flush(): FlushStatus {
    synchronized(DiagnosticsStorage.LOCK) {
      if (inFlight) return FlushStatus.DONE
      inFlight = true
    }
    try {
      return flushOnce()
    } finally {
      synchronized(DiagnosticsStorage.LOCK) { inFlight = false }
    }
  }

  private fun flushOnce(): FlushStatus {
    if (!settings.canSend()) return FlushStatus.NOTHING_TO_SEND
    val endpoint = endpointProvider() ?: return FlushStatus.NOTHING_TO_SEND
    seal()
    var result = FlushStatus.DONE
    while (true) {
      // Re-check consent / switch at send time; NOT_GRANTED was wiped by the setter.
      if (!settings.canSend()) return FlushStatus.NOTHING_TO_SEND
      val now = clock()
      val day = Math.floorDiv(now, DiagnosticsRecorder.DAY_MS)
      val batch = storage.withPending { list -> list.filter { it.nextAttemptAt <= now }.minByOrNull { it.createdAt } }
        ?: break
      val allowed = storage.update { s ->
        s.rollDay(day)
        if (s.batchesToday >= settings.maxBatchesPerDay()) false else { s.batchesToday++; true }
      }
      if (!allowed) {
        DiagnosticsLog.debug("diagnostics: daily batch cap reached; keeping queued batches")
        return FlushStatus.DONE
      }
      when (val outcome = send(endpoint, batch)) {
        Outcome.Sent, Outcome.Drop -> storage.withPending { it.removeAll { b -> b.batchId == batch.batchId } }
        is Outcome.Retry -> {
          storage.withPending { list ->
            val i = list.indexOfFirst { it.batchId == batch.batchId }
            if (i >= 0) {
              val tries = batch.attempts + 1
              val next = outcome.at ?: (clock() + min(MAX_BACKOFF_MS, (BASE_BACKOFF_MS * 2.0.pow(min(tries, 8))).toLong()))
              list[i] = PendingBatch(batch.batchId, batch.body, batch.createdAt, tries, next)
            }
          }
          result = FlushStatus.RETRY_LATER
          break
        }
      }
    }
    return result
  }

  /** True when queued batches exist that have not been sent. */
  fun hasPending(): Boolean = storage.hasPending()

  private sealed class Outcome {
    data object Sent : Outcome()
    data object Drop : Outcome()
    data class Retry(val at: Long?) : Outcome()
  }

  private fun send(endpoint: DiagnosticsEndpoint, batch: PendingBatch): Outcome {
    return try {
      val response = endpoint.transport.execute(
        HttpRequest(
          method = "POST",
          path = PATH,
          headers = mapOf(
            "X-ComRaid-App-Id" to endpoint.appId,
            "User-Agent" to "ComRaid-Android/$sdkVersion",
            "X-ComRaid-SDK" to "android/$sdkVersion",
          ),
          body = batch.body,
        ),
      )
      val code = response.statusCode
      DiagnosticsLog.debug("diagnostics: upload status=$code")
      when {
        code in 200..299 -> Outcome.Sent
        code == 400 || code == 413 -> Outcome.Drop
        code == 429 -> {
          val ra = response.headers.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.trim()
          val at = ra?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it.length < 9 }
            ?.let { clock() + min(it.toLong() * 1000L, MAX_RETRY_AFTER_MS) }
          Outcome.Retry(at)
        }
        code >= 500 || code == 408 -> Outcome.Retry(null)
        code in 400..499 -> Outcome.Drop
        else -> Outcome.Retry(null)
      }
    } catch (_: Exception) {
      Outcome.Retry(null)
    }
  }

  /** Moves the aggregate into persisted, size-bounded batches. */
  private fun seal() {
    val now = clock()
    storage.update { s ->
      if (s.isEmpty()) return@update
      val counters = s.counters.values.map { counterJson(it).toString() }
      val failures = s.failures.values.map { failureJson(it).toString() }
      val batches = buildBatches(counters, failures, now)
      storage.withPending { list ->
        list.addAll(batches)
        while (list.size > MAX_PENDING_BATCHES) list.removeAt(0)
      }
      s.counters.clear()
      s.failures.clear()
    }
  }

  private fun buildBatches(counters: List<String>, failures: List<String>, now: Long): List<PendingBatch> {
    val out = mutableListOf<PendingBatch>()
    var ci = 0
    var fi = 0
    while (ci < counters.size || fi < failures.size) {
      val c = mutableListOf<String>()
      val f = mutableListOf<String>()
      var bytes = OVERHEAD_BYTES
      while (ci < counters.size && c.size < MAX_ENTRIES && bytes + counters[ci].length + 1 <= MAX_BODY_BYTES) {
        bytes += counters[ci].length + 1
        c += counters[ci++]
      }
      while (fi < failures.size && f.size < MAX_ENTRIES && bytes + failures[fi].length + 1 <= MAX_BODY_BYTES) {
        bytes += failures[fi].length + 1
        f += failures[fi++]
      }
      if (c.isEmpty() && f.isEmpty()) { // single oversized entry (cannot happen with scrubbed fields); skip it
        if (ci < counters.size) ci++ else fi++
        continue
      }
      val id = idGenerator()
      val body = JSONObject()
        .put("schema_version", 1)
        .put("batch_id", id)
        .put("sent_at", rfc3339(now))
        .put("sdk", JSONObject().put("platform", "android").put("version", Scrubber.dim(sdkVersion)))
        .put("counters", JSONArray("[" + c.joinToString(",") + "]"))
        .put("failures", JSONArray("[" + f.joinToString(",") + "]"))
        .toString()
      out += PendingBatch(id, body, now)
    }
    return out
  }

  private fun counterJson(e: CounterEntry): JSONObject = JSONObject()
    .put("operation", e.operation).put("window_start", rfc3339(e.windowStart))
    .put("attempts", e.attempts).put("successes", e.successes).put("failures", e.failures)
    .put("dims", e.dims.toJson())

  private fun failureJson(e: FailureEntry): JSONObject {
    val o = JSONObject().put("operation", e.operation).put("error_class", e.errorClass)
    if (e.httpStatus != null) o.put("http_status", e.httpStatus)
    return o.put("first_seen", rfc3339(e.firstSeen)).put("last_seen", rfc3339(e.lastSeen))
      .put("count", e.count).put("dims", e.dims.toJson())
  }

  companion object {
    const val PATH = "/mobile/diagnostics"
    const val MAX_ENTRIES = 200
    const val MAX_BODY_BYTES = 56_000 // server limit is 64 KiB; leave headroom (ASCII-only fields)
    const val OVERHEAD_BYTES = 400
    const val MAX_PENDING_BATCHES = 20
    const val BASE_BACKOFF_MS = 30_000.0
    const val MAX_BACKOFF_MS = 6L * 3_600_000L
    const val MAX_RETRY_AFTER_MS = 24L * 3_600_000L

    @Volatile private var inFlight = false

    fun rfc3339(ms: Long): String =
      SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(ms))

    /** Default endpoint from persisted config; null when the SDK was never configured. */
    fun endpointFromConfig(context: Context): DiagnosticsEndpoint? {
      val cfg = SdkConfigStore(context.applicationContext ?: context).load() ?: return null
      return DiagnosticsEndpoint(cfg.appId, UrlConnectionHttpTransport(cfg.apiBaseUrl))
    }
  }
}
