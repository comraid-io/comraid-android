package com.comraid.android.internal.diagnostics

import android.content.Context
import android.os.Build
import com.comraid.android.ComRaidConsent
import com.comraid.android.ComRaidFailureEvent
import com.comraid.android.internal.SdkVersion
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Supplies device / app dimensions. Fixed key set; values are scrubbed again by the recorder. */
internal fun interface DimsProvider {
  fun dims(): Dims
}

internal class AndroidDimsProvider(private val context: Context, private val sdkVersion: String) : DimsProvider {
  override fun dims(): Dims {
    val appVersion = try {
      context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: Throwable) {
      null
    }
    return Dims(sdkVersion, Build.VERSION.RELEASE.orEmpty(), Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty(), appVersion.orEmpty())
  }
}

/**
 * THE single entry point every SDK operation reports its FINAL outcome to (after retries).
 * Never throws; safe in a process that never called ComRaid.configure (push-only cold start):
 * obtain via [from] with any Context.
 *
 * Wiring wave: call [recordSuccess] / [recordFailure] / [track] once per operation outcome.
 */
internal class DiagnosticsRecorder(
  private val settings: DiagnosticsSettings,
  private val storage: DiagnosticsStorage,
  private val dimsProvider: DimsProvider,
  private val sdkVersion: String = SdkVersion.VALUE,
  private val clock: () -> Long = { System.currentTimeMillis() },
  private val executor: Executor = SHARED_EXECUTOR,
  private val scheduler: DiagnosticsFlushScheduler? = null,
  private val flushDelayMs: Long = DEFAULT_FLUSH_DELAY_MS
) {

  fun recordSuccess(operation: String) {
    record(operation, null, null, success = true)
  }

  fun recordFailure(operation: String, errorClass: String, httpStatus: Int? = null) {
    record(operation, errorClass, httpStatus, success = false)
  }

  /** Records a final failure from a Throwable by TYPE only (message is never read). */
  fun recordThrowable(operation: String, t: Throwable) {
    try {
      if (ErrorClassifier.isCancellation(t)) return
      record(operation, ErrorClassifier.classify(t), null, success = false)
    } catch (_: Throwable) {
    }
  }

  /** Runs [block], reports success or failure once, and rethrows the original exception. */
  inline fun <T> track(operation: String, block: () -> T): T {
    val result = try {
      block()
    } catch (e: Exception) {
      recordThrowable(operation, e)
      throw e
    }
    recordSuccess(operation)
    return result
  }

  fun consent(): ComRaidConsent = settings.consent()
  fun reportingEnabled(): Boolean = settings.reportingEnabled()

  fun onConsentChanged(state: ComRaidConsent) {
    settings.setConsent(state)
    afterSettingsChange()
  }

  fun onReportingEnabledChanged(enabled: Boolean) {
    settings.setReportingEnabled(enabled)
    afterSettingsChange()
  }

  private fun afterSettingsChange() {
    if (!settings.collecting()) {
      storage.wipe()
      DiagnosticsLog.debug("diagnostics: stored data wiped")
    } else if (settings.canSend()) {
      scheduleIfNeeded(force = true)
    }
  }

  private fun record(operation: String, errorClass: String?, httpStatus: Int?, success: Boolean) {
    try {
      val op = Scrubber.operation(operation)
      if (op == null) {
        DiagnosticsLog.debug("diagnostics: dropped record with invalid operation name")
        return
      }
      val now = clock()
      val ec = if (success) null else Scrubber.errorClass(errorClass)
      val status = if (success) null else Scrubber.httpStatus(httpStatus)
      if (!success) {
        DiagnosticsLog.warn("operation=$op failed errorClass=$ec" + (status?.let { " status=$it" } ?: ""))
        DiagnosticsListeners.dispatch(ComRaidFailureEvent(op, ec!!, status, now, sdkVersion))
      }
      executor.execute {
        try {
          store(op, ec, status, now, success)
        } catch (_: Throwable) {
        }
      }
    } catch (_: Throwable) {
      // never into the host
    }
  }

  private fun store(op: String, ec: String?, status: Int?, now: Long, success: Boolean) {
    if (!settings.collecting()) return
    val dims = Scrubber.dims(dimsProvider.dims().copy(sdkVersion = sdkVersion))
    val window = now - Math.floorMod(now, HOUR_MS)
    val day = Math.floorDiv(now, DAY_MS)
    val recordCap = settings.maxRecordsPerDay()
    storage.update { s ->
      s.rollDay(day)
      val ckey = "$op|$window|${dims.key()}"
      val counter = s.counters.getOrPut(ckey) { CounterEntry(op, window, dims) }
      counter.attempts = Scrubber.count(counter.attempts + 1)
      if (success) {
        counter.successes = Scrubber.count(counter.successes + 1)
      } else {
        counter.failures = Scrubber.count(counter.failures + 1)
      }
      evictCounters(s)

      if (!success) {
        val probe = FailureEntry(op, ec!!, status, dims, now, now, 1)
        val existing = s.failures[probe.key()]
        if (existing != null) {
          existing.count = Scrubber.count(existing.count + 1)
          existing.lastSeen = now
        } else if (s.recordsToday < recordCap && s.failures.size < MAX_STORED_FAILURES) {
          s.recordsToday++
          s.failures[probe.key()] = probe
        } else {
          // Over the per-device cap: count into one aggregate bucket per (operation, dims).
          val agg = FailureEntry(op, OVERFLOW, null, dims, now, now, 1)
          val e = s.failures[agg.key()]
          if (e != null) {
            e.count = Scrubber.count(e.count + 1)
            e.lastSeen = now
          } else {
            s.failures[agg.key()] = agg
          }
        }
      }
    }
    scheduleIfNeeded(force = false)
  }

  private fun evictCounters(s: DiagnosticsState) {
    while (s.counters.size > MAX_STORED_COUNTERS) {
      val oldest = s.counters.values.minByOrNull { it.windowStart } ?: return
      s.counters.remove(oldest.key())
    }
  }

  private fun scheduleIfNeeded(force: Boolean) {
    val sched = scheduler ?: return
    if (!settings.canSend()) return
    val now = clock()
    val due = storage.update { s ->
      val ok = force || now - s.lastScheduleAt >= flushDelayMs
      if (ok) s.lastScheduleAt = now
      ok
    }
    if (due) {
      try {
        sched.schedule(flushDelayMs)
      } catch (_: Throwable) {
      }
    }
  }

  companion object {
    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 86_400_000L
    const val OVERFLOW = "overflow"
    const val MAX_STORED_COUNTERS = 300
    const val MAX_STORED_FAILURES = 200
    const val DEFAULT_FLUSH_DELAY_MS = 15L * 60_000L

    private val SHARED_EXECUTOR: Executor = Executors.newSingleThreadExecutor { r ->
      Thread(r, "comraid-diagnostics").apply { isDaemon = true }
    }

    /** Builds a recorder from persisted state only; no prior ComRaid.configure needed. */
    fun from(context: Context): DiagnosticsRecorder {
      val app = context.applicationContext ?: context
      val kv = PrefsDiagnosticsStore(app)
      return DiagnosticsRecorder(
        settings = DiagnosticsSettings(kv),
        storage = DiagnosticsStorage(kv),
        dimsProvider = AndroidDimsProvider(app, SdkVersion.VALUE),
        scheduler = WorkManagerDiagnosticsFlushScheduler(app)
      )
    }
  }
}
