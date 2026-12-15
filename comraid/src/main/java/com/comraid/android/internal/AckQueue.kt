package com.comraid.android.internal

import androidx.annotation.VisibleForTesting
import com.comraid.android.internal.diagnostics.CorruptionReporter
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.internal.diagnostics.ErrorClassifier
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.internal.diagnostics.failure
import kotlin.math.min
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject

internal enum class AckKind(val wire: String) {
  DELIVERED("delivered"),
  OPENED("opened"),

  /** In-app messages only: the user dismissed the message. */
  DISMISSED("dismissed")
  ;

  companion object {
    fun fromWire(value: String): AckKind? = entries.firstOrNull { it.wire == value }
  }
}

internal data class QueuedAck(
  val deliveryId: String,
  val attributionToken: String,
  val kind: AckKind,
  val actionId: String? = null,
  val enqueuedAt: Long,
  val attempts: Int = 0,
  val nextAttemptAt: Long,
  /** Error class / status of the last failed send, kept only so an ACK that finally expires can be classified. */
  val lastErrorClass: String? = null,
  val lastHttpStatus: Int? = null
)

/**
 * Durable delivery ACK queue. Persists to [AckQueueStore] so background FCM /
 * receivers can enqueue and flush without a foreground [com.comraid.android.ComRaid] init.
 *
 * Enqueue and flush share [flushLock]. At most one flush runs network I/O at a time;
 * items enqueued while a flush is in flight are kept and flushed later. Claimed items
 * stay durable until SUCCESS/DROP so a process death mid-send can re-flush on restart.
 */
internal class AckQueue(
  apiBaseUrl: String,
  private val store: AckQueueStore,
  private val transport: HttpTransport,
  private val clock: () -> Long = { System.currentTimeMillis() },
  private val maxSize: Int = DEFAULT_MAX_SIZE,
  private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
  private val maxFlush: Int = DEFAULT_MAX_FLUSH,
  private val flushScheduler: AckFlushScheduler? = null,
  private val reporter: DiagnosticsReporter = DiagnosticsReporter.NONE
) {
  private val corruption = CorruptionReporter(reporter)
  private val baseUrl = apiBaseUrl.trimEnd('/')

  fun storageKey(): String = "comraid:$baseUrl:ack-queue"

  fun sentStorageKey(): String = "comraid:$baseUrl:ack-sent"

  fun enqueueFromPayload(kind: AckKind, data: Map<String, String>?, actionId: String? = null): Boolean {
    val attribution = PushPayload.attribution(data) ?: return false
    enqueue(
      QueuedAck(
        deliveryId = attribution.deliveryId,
        attributionToken = attribution.attributionToken,
        kind = kind,
        actionId = actionId?.takeIf { it.isNotBlank() },
        enqueuedAt = clock(),
        attempts = 0,
        nextAttemptAt = clock()
      )
    )
    return true
  }

  fun enqueue(event: QueuedAck) {
    val accepted = synchronized(flushLock) {
      enqueueLocked(event)
    }
    if (accepted) {
      flushScheduler?.schedule()
    }
  }

  /**
   * [flush] on the SDK's ACK thread. Use from the main thread (activities, receivers,
   * `Application.onCreate`), where Android rejects network I/O.
   */
  fun flushAsync() {
    flushExecutor.execute { runCatching { flush() } }
  }

  /** True when unsent ACKs remain durable (ready or backed off, within max age). */
  fun hasPending(): Boolean = synchronized(flushLock) {
    val now = clock()
    load().any { now - it.enqueuedAt <= maxAgeMs }
  }

  /**
   * Test hook. Flushes do not overlap and the flag is shared by the whole process, so a flush that an
   * earlier test started on the shared ack thread can make [flush] return at once. Waits for it to finish.
   */
  @VisibleForTesting
  internal fun awaitNoFlushInFlight(timeoutMillis: Long = 5_000) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (flushInFlight && System.nanoTime() < deadline) Thread.sleep(5)
  }

  /**
   * Blocking network flush; call from a background thread.
   * At most one flush is in flight per process; a concurrent call returns immediately.
   */
  fun flush() {
    synchronized(flushLock) {
      if (flushInFlight) return
      flushInFlight = true
    }
    try {
      flushOnce()
    } finally {
      synchronized(flushLock) {
        flushInFlight = false
      }
    }
  }

  /** @return true when the event was written to the durable queue. */
  private fun enqueueLocked(event: QueuedAck): Boolean {
    val now = clock()
    pruneSentLocked(now)
    if (wasSentRecentlyLocked(event, now)) return false

    var items = dropExpired(load(), now)
    val key = eventKey(event)
    items = items.filter { eventKey(it) != key }
    items = items + event
    items = dropOverflow(items)
    save(items)
    return true
  }

  private fun flushOnce() {
    val ready: List<QueuedAck>
    synchronized(flushLock) {
      val now = clock()
      pruneSentLocked(now)
      val loaded = load()
      val items = loaded.filter { now - it.enqueuedAt <= maxAgeMs }
      ready = items.filter { it.nextAttemptAt <= now }.take(maxFlush)
      if (ready.isEmpty()) {
        // Saving drops the expired ACKs for good: that is their final outcome.
        reportExpired(loaded, now)
        save(items)
        return
      }
      // Keep claimed items durable until SUCCESS/DROP so a process death mid-send
      // can re-flush on restart. Concurrent flushes are blocked by flushInFlight;
      // concurrent enqueues merge under flushLock after network I/O.
    }

    val retries = mutableListOf<QueuedAck>()
    val finished = mutableListOf<QueuedAck>()
    for (event in ready) {
      when (val result = send(event)) {
        // The ACK reached a final state: report it once. A retryable failure stays queued and is not an outcome.
        SendResult.SUCCESS -> {
          finished += event
          reporter.success(Operations.ACK_SEND)
        }

        is SendResult.DROP -> {
          finished += event
          reporter.failure(Operations.ACK_SEND, result.outcome)
        }

        is SendResult.RETRY -> {
          val attempts = event.attempts + 1
          val nextAt = result.nextAttemptAt
            ?: (clock() + min(60_000L, (1000.0 * 2.0.pow(min(attempts, 5))).toLong()))
          com.comraid.android.internal.diagnostics.DiagnosticsLog.debug(
            "ack_send retry later attempts=$attempts status=${result.outcome.httpStatus} errorClass=${result.outcome.errorClass}"
          )
          retries += event.copy(
            attempts = attempts,
            nextAttemptAt = nextAt,
            lastErrorClass = result.outcome.errorClass,
            lastHttpStatus = result.outcome.httpStatus
          )
        }
      }
    }

    synchronized(flushLock) {
      val now = clock()
      // SUCCESS and DROP both leave the queue; both count as already-sent within TTL so
      // trampoline + consumeLaunchIntent (and action vs body) do not re-POST the same Delivery.
      for (event in finished) {
        markSentLocked(event, now)
      }
      val finishedKeys = finished.map { eventKey(it) }.toSet()

      var items = dropExpired(load(), now)
      // Drop only items this flush finished; leave concurrent enqueues and unfinished claims.
      items = items.filter { eventKey(it) !in finishedKeys }
      for (retry in retries) {
        val key = eventKey(retry)
        if (wasSentRecentlyLocked(retry, now)) continue
        items = items.filter { eventKey(it) != key } + retry
      }
      items = dropOverflow(items)
      save(items)
    }
  }

  /** Expired ACKs leave the queue for good: that is their final (failed) outcome. */
  private fun dropExpired(items: List<QueuedAck>, now: Long): List<QueuedAck> {
    reportExpired(items, now)
    return items.filter { now - it.enqueuedAt <= maxAgeMs }
  }

  private fun reportExpired(items: List<QueuedAck>, now: Long) {
    items.filter { now - it.enqueuedAt > maxAgeMs }.forEach {
      reporter.failure(Operations.ACK_SEND, it.lastErrorClass ?: ErrorClassifier.TIMEOUT, it.lastHttpStatus)
    }
  }

  /** Over capacity the oldest ACKs are dropped for good: a final failed outcome each. */
  private fun dropOverflow(items: List<QueuedAck>): List<QueuedAck> {
    if (items.size <= maxSize) return items
    val dropped = items.size - maxSize
    repeat(dropped) { reporter.failure(Operations.ACK_SEND, ErrorClassifier.STORAGE) }
    return items.drop(dropped)
  }

  private fun send(event: QueuedAck): SendResult {
    val path = "/deliveries/${event.deliveryId}/${event.kind.wire}"
    val body = JSONObject().put("attribution_token", event.attributionToken)
    if (event.kind == AckKind.OPENED && !event.actionId.isNullOrBlank()) {
      body.put("action_id", event.actionId)
    }
    val outcome = try {
      HttpOutcome.fromResponse(
        transport.execute(
          HttpRequest(
            method = "POST",
            path = path,
            headers = SdkHeaders.identification(),
            body = body.toString()
          )
        )
      )
    } catch (e: Exception) {
      HttpOutcome.fromException(e)
    }
    return when {
      outcome.success -> SendResult.SUCCESS
      outcome.retryable -> SendResult.RETRY(outcome.retryAfterMs?.let { clock() + it }, outcome)
      else -> SendResult.DROP(outcome)
    }
  }

  private fun load(): List<QueuedAck> {
    val raw = store.get(storageKey()) ?: return emptyList()
    return try {
      val array = JSONArray(raw)
      buildList {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val kind = AckKind.fromWire(obj.optString("kind")) ?: continue
          val deliveryId = obj.optString("deliveryId").takeIf { it.isNotBlank() } ?: continue
          val token = obj.optString("attributionToken").takeIf { it.isNotBlank() } ?: continue
          add(
            QueuedAck(
              deliveryId = deliveryId,
              attributionToken = token,
              kind = kind,
              actionId = obj.optString("actionId").takeIf { it.isNotBlank() },
              enqueuedAt = obj.optLong("enqueuedAt"),
              attempts = obj.optInt("attempts"),
              nextAttemptAt = obj.optLong("nextAttemptAt"),
              lastErrorClass = obj.optString("lastErrorClass").takeIf { it.isNotBlank() },
              lastHttpStatus = if (obj.has("lastHttpStatus")) obj.optInt("lastHttpStatus") else null
            )
          )
        }
      }
    } catch (_: Exception) {
      // Unreadable queue: it is discarded (the next save rewrites it).
      corruption.parseFallback(raw)
      emptyList()
    }
  }

  private fun save(items: List<QueuedAck>) {
    val array = JSONArray()
    items.forEach { event ->
      val obj = JSONObject()
        .put("deliveryId", event.deliveryId)
        .put("attributionToken", event.attributionToken)
        .put("kind", event.kind.wire)
        .put("enqueuedAt", event.enqueuedAt)
        .put("attempts", event.attempts)
        .put("nextAttemptAt", event.nextAttemptAt)
      if (event.actionId != null) {
        obj.put("actionId", event.actionId)
      }
      if (event.lastErrorClass != null) obj.put("lastErrorClass", event.lastErrorClass)
      if (event.lastHttpStatus != null) obj.put("lastHttpStatus", event.lastHttpStatus)
      array.put(obj)
    }
    store.set(storageKey(), array.toString())
  }

  private fun loadSent(): MutableMap<String, Long> {
    val raw = store.get(sentStorageKey()) ?: return mutableMapOf()
    return try {
      val array = JSONArray(raw)
      val out = mutableMapOf<String, Long>()
      for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val key = obj.optString("key").takeIf { it.isNotBlank() } ?: continue
        out[key] = obj.optLong("sentAt")
      }
      out
    } catch (_: Exception) {
      corruption.parseFallback(raw)
      mutableMapOf()
    }
  }

  private fun saveSent(sent: Map<String, Long>) {
    val array = JSONArray()
    sent.forEach { (key, sentAt) ->
      array.put(JSONObject().put("key", key).put("sentAt", sentAt))
    }
    store.set(sentStorageKey(), array.toString())
  }

  private fun pruneSentLocked(now: Long) {
    val sent = loadSent().filterValues { now - it <= maxAgeMs }
    saveSent(sent)
  }

  private fun wasSentRecentlyLocked(event: QueuedAck, now: Long): Boolean {
    val sentAt = loadSent()[eventKey(event)] ?: return false
    return now - sentAt <= maxAgeMs
  }

  private fun markSentLocked(event: QueuedAck, now: Long) {
    val sent = loadSent()
    sent[eventKey(event)] = now
    saveSent(sent.filterValues { now - it <= maxAgeMs })
  }

  /** Dedupe key: Delivery id + kind (opened is one per Delivery, action id ignored). */
  private fun eventKey(event: QueuedAck): String = "${event.kind.wire}:${event.deliveryId}"

  private sealed class SendResult {
    data object SUCCESS : SendResult()
    data class DROP(val outcome: HttpOutcome) : SendResult()
    data class RETRY(val nextAttemptAt: Long?, val outcome: HttpOutcome) : SendResult()
  }

  private companion object {
    const val DEFAULT_MAX_SIZE = 100
    const val DEFAULT_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    const val DEFAULT_MAX_FLUSH = 20

    // Process-wide: every AckQueue instance shares one store, so flushes must not overlap.
    val flushLock = Any()

    @Volatile
    var flushInFlight = false
    val flushExecutor: java.util.concurrent.Executor =
      java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "comraid-ack-flush").apply { isDaemon = true }
      }
  }
}
