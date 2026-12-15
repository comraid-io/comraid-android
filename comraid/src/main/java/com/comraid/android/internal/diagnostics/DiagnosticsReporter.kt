package com.comraid.android.internal.diagnostics

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.comraid.android.internal.HttpOutcome
import com.comraid.android.models.ComRaidException

/** Operation wire names (the server accepts `^[a-z][a-z0-9_]{1,31}$`). */
internal object Operations {
  const val REGISTER = "register"
  const val SESSION = "session"
  const val TOKEN_REFRESH = "token_refresh"
  const val PUSH_RECEIVE = "push_receive"
  const val PUSH_DISPLAY = "push_display"
  const val PUSH_DELETED = "push_deleted"
  const val ACK_SEND = "ack_send"
  const val IN_APP_FETCH = "in_app_fetch"
  const val LOCAL_RESTORE = "local_restore"
  const val STORAGE_RECOVERY = "storage_recovery"

  /** Entry points the system calls into. An unexpected error there is reported and swallowed. */
  const val ENTRY_MESSAGE = "entry_message"
  const val ENTRY_TOKEN = "entry_token"
  const val ENTRY_BOOT = "entry_boot"
  const val ENTRY_ALARM = "entry_alarm"
  const val ENTRY_DISMISS = "entry_dismiss"
  const val ENTRY_OPEN = "entry_open"
}

/**
 * What SDK components call to report the FINAL outcome of an operation. Implementations never
 * throw. Components take one as an optional constructor argument ([NONE] by default) so they stay
 * testable without an Android Context; production code passes [Diag.forContext].
 */
internal interface DiagnosticsReporter {
  fun success(operation: String)

  fun failure(operation: String, errorClass: String, httpStatus: Int? = null)

  /** Failure from a Throwable, by type (and HTTP status / class carried by an API error). Never reads messages. */
  fun throwable(operation: String, t: Throwable)

  companion object {
    val NONE: DiagnosticsReporter = object : DiagnosticsReporter {
      override fun success(operation: String) = Unit
      override fun failure(operation: String, errorClass: String, httpStatus: Int?) = Unit
      override fun throwable(operation: String, t: Throwable) = Unit
    }
  }
}

/** Failure from an [HttpOutcome] (status + error class, never an exception class). */
internal fun DiagnosticsReporter.failure(operation: String, outcome: HttpOutcome) {
  failure(operation, outcome.errorClass ?: ErrorClassifier.UNKNOWN, outcome.httpStatus)
}

internal class RecorderReporter(private val recorder: () -> DiagnosticsRecorder?) : DiagnosticsReporter {
  override fun success(operation: String) {
    try {
      recorder()?.recordSuccess(operation)
    } catch (_: Throwable) {
    }
  }

  override fun failure(operation: String, errorClass: String, httpStatus: Int?) {
    try {
      recorder()?.recordFailure(operation, errorClass, httpStatus)
    } catch (_: Throwable) {
    }
  }

  override fun throwable(operation: String, t: Throwable) {
    try {
      if (t is ComRaidException.ApiError) {
        val status = t.httpStatus
        val errorClass = t.errorClass
        if (status != null || errorClass != null) {
          recorder()?.recordFailure(
            operation,
            errorClass ?: ErrorClassifier.classifyHttp(status!!),
            status
          )
          return
        }
      }
      recorder()?.recordThrowable(operation, t)
    } catch (_: Throwable) {
    }
  }
}

internal object Diag {
  /** Test seam: replaces every reporter handed out by [forContext]. */
  @VisibleForTesting
  @Volatile
  var override: DiagnosticsReporter? = null

  /** Reporter for [context]; a no-op without one. Works in any process, configured or not. */
  fun forContext(context: Context?): DiagnosticsReporter {
    override?.let { return it }
    if (context == null) return DiagnosticsReporter.NONE
    return RecorderReporter { DiagnosticsRecorder.from(context) }
  }
}

/**
 * Reports a parse fallback (stored data unreadable and discarded) once per distinct corrupt value,
 * so a store that is read many times does not inflate the counters.
 */
internal class CorruptionReporter(private val reporter: DiagnosticsReporter) {
  @Volatile private var lastReported: Int? = null

  fun parseFallback(raw: String) {
    val h = raw.hashCode()
    if (lastReported == h) return
    lastReported = h
    reporter.failure(Operations.STORAGE_RECOVERY, ErrorClassifier.PARSE)
  }
}
