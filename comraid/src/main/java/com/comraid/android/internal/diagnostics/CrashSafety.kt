package com.comraid.android.internal.diagnostics

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.comraid.android.internal.SdkVersion
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One ComRaid crash, reduced to what the diagnostics wire accepts: where it happened, the type of
 * error, the SDK version that crashed, and when. Never a message, a stack trace or a host class name.
 */
internal data class CrashReport(val operation: String, val errorClass: String, val sdkVersion: String, val atMillis: Long) {
  fun encode(): String = listOf(operation, errorClass, sdkVersion, atMillis.toString()).joinToString("\n")

  companion object {
    /** Re-validates every field, so a damaged or hand-edited file can never reach the wire. */
    fun decode(raw: String): CrashReport? {
      val parts = raw.split('\n')
      if (parts.size != 4) return null
      val operation = Scrubber.operation(parts[0]) ?: return null
      val errorClass = parts[1].takeIf { Scrubber.errorClass(it) == it } ?: return null
      val at = parts[3].toLongOrNull() ?: return null
      return CrashReport(operation, errorClass, parts[2], at)
    }
  }
}

/**
 * One small file with the latest crash. A dying process only writes it, and the report is sent at the
 * next start. Keeping one record means a crash loop reports once, not hundreds of times.
 */
internal class CrashReportStore(private val dir: File) {
  private val file get() = File(dir, FILE_NAME)

  fun save(report: CrashReport) {
    try {
      dir.mkdirs()
      file.writeText(report.encode())
    } catch (_: Throwable) {
    }
  }

  /** Returns the saved crash and removes it, so it is never reported twice. */
  fun takePending(): CrashReport? = try {
    if (file.exists()) {
      val raw = file.readText()
      file.delete()
      CrashReport.decode(raw)
    } else {
      null
    }
  } catch (_: Throwable) {
    null
  }

  companion object {
    const val FILE_NAME = "comraid-crash.txt"
  }
}

/**
 * Sees every uncaught exception in the process. A ComRaid crash is saved for the next start, and the
 * exception is then always passed on to the handler that was there before, so the host's own crash
 * tool (Crashlytics, Sentry) and Android's normal crash dialog behave exactly as without ComRaid.
 */
internal class CrashHandler(
  private val collecting: () -> Boolean,
  private val store: CrashReportStore,
  internal val previous: Thread.UncaughtExceptionHandler?,
  private val sdkVersion: String = SdkVersion.VALUE,
  private val clock: () -> Long = { System.currentTimeMillis() }
) : Thread.UncaughtExceptionHandler {
  override fun uncaughtException(thread: Thread, error: Throwable) {
    try {
      if (collecting()) {
        CrashAttribution.describe(error)?.let { (operation, errorClass) ->
          store.save(CrashReport(operation, errorClass, sdkVersion, clock()))
        }
      }
    } catch (_: Throwable) {
      // Nothing may stop the crash from reaching the previous handler.
    } finally {
      previous?.uncaughtException(thread, error)
    }
  }
}

/** Installs the crash handler and reports a crash saved by an earlier run, once per process. */
internal object CrashSafety {
  private val started = AtomicBoolean(false)

  /** Cheap and safe to call from any entry point. Never throws. */
  fun start(context: Context) {
    try {
      if (!started.compareAndSet(false, true)) return
      val app = context.applicationContext ?: context
      install(app)
      flushPending(app)
    } catch (_: Throwable) {
    }
  }

  internal fun install(app: Context) {
    val current = Thread.getDefaultUncaughtExceptionHandler()
    if (current is CrashHandler) return
    val settings = DiagnosticsSettings(PrefsDiagnosticsStore(app))
    Thread.setDefaultUncaughtExceptionHandler(CrashHandler({ settings.collecting() }, storeFor(app), current))
  }

  /**
   * Sends the crash saved by the previous run through the normal diagnostics path, which applies
   * consent and the daily caps. A crash from an older SDK version is dropped: it would be filed
   * under the wrong version.
   */
  internal fun flushPending(app: Context, reporter: DiagnosticsReporter = Diag.forContext(app), sdkVersion: String = SdkVersion.VALUE) {
    val report = storeFor(app).takePending() ?: return
    if (report.sdkVersion != sdkVersion) return
    reporter.failure(report.operation, report.errorClass)
  }

  private fun storeFor(app: Context) = CrashReportStore(app.noBackupFilesDir)

  @VisibleForTesting
  fun resetForTests() {
    started.set(false)
    (Thread.getDefaultUncaughtExceptionHandler() as? CrashHandler)?.let {
      Thread.setDefaultUncaughtExceptionHandler(it.previous)
    }
  }
}
