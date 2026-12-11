@file:Suppress("unused") // public API: called by host apps

package com.comraid.android

import android.content.Context
import com.comraid.android.internal.diagnostics.DiagnosticsListeners
import com.comraid.android.internal.diagnostics.DiagnosticsLog
import com.comraid.android.internal.diagnostics.DiagnosticsRecorder
import com.comraid.android.listeners.ComRaidFailureListener

/**
 * Host controls for SDK diagnostics (operation success/failure counters and scrubbed failure
 * records). Nothing from the host app is captured and no crash handler is installed.
 * Every method is safe to call from any thread, in any process, and never throws.
 */
public object ComRaidDiagnostics {
  /** Consent changes apply immediately; [ComRaidConsent.NOT_GRANTED] wipes stored diagnostics data. */
  @JvmStatic
  public fun setConsent(context: Context, state: ComRaidConsent) {
    try {
      DiagnosticsRecorder.from(context).onConsentChanged(state)
    } catch (_: Throwable) {
    }
  }

  @JvmStatic
  public fun getConsent(context: Context): ComRaidConsent = try {
    DiagnosticsRecorder.from(context).consent()
  } catch (_: Throwable) {
    ComRaidConsent.NOT_GRANTED
  }

  /** Master switch for OFF-DEVICE reporting. Default true. Disabling also wipes stored data. */
  @JvmStatic
  public fun setReportingEnabled(context: Context, enabled: Boolean) {
    try {
      DiagnosticsRecorder.from(context).onReportingEnabledChanged(enabled)
    } catch (_: Throwable) {
    }
  }

  @JvmStatic
  public fun isReportingEnabled(context: Context): Boolean = try {
    DiagnosticsRecorder.from(context).reportingEnabled()
  } catch (_: Throwable) {
    false
  }

  /** logcat verbosity. Default [ComRaidLogLevel.WARN]. Sensitive values are never printed. */
  @JvmStatic
  public fun setLogLevel(level: ComRaidLogLevel) {
    DiagnosticsLog.level = level
  }

  /**
   * Receives every final failure of an SDK operation (after retries), regardless of consent
   * or the reporting switch. Invoked off the caller's thread; exceptions are swallowed.
   */
  @JvmStatic
  public fun addFailureListener(listener: ComRaidFailureListener): ComRaidListenerToken = DiagnosticsListeners.add(listener)

  @JvmStatic
  public fun removeFailureListener(token: ComRaidListenerToken) {
    DiagnosticsListeners.remove(token)
  }
}

/**
 * Consent for SDK diagnostics. String-backed, not an enum, so values can be added later; do not
 * use an exhaustive `when` without an `else`.
 */
public class ComRaidConsent private constructor(internal val wire: String) {
  override fun equals(other: Any?): Boolean = other is ComRaidConsent && other.wire == wire
  override fun hashCode(): Int = wire.hashCode()
  override fun toString(): String = wire

  public companion object {
    /** Diagnostics are collected and sent. */
    @JvmField public val GRANTED: ComRaidConsent = ComRaidConsent("granted")

    /** Diagnostics are collected and kept on the device; nothing is sent. */
    @JvmField public val PENDING: ComRaidConsent = ComRaidConsent("pending")

    /** Nothing is collected; stored data is wiped. */
    @JvmField public val NOT_GRANTED: ComRaidConsent = ComRaidConsent("not_granted")

    internal fun fromWire(value: String): ComRaidConsent? = listOf(GRANTED, PENDING, NOT_GRANTED).firstOrNull { it.wire == value }
  }
}

/** logcat verbosity. Extensible (not an enum); compare with `==` or [isAtLeast]. */
public class ComRaidLogLevel private constructor(private val name: String, internal val severity: Int) {
  /** True when this level prints at least as much as [other]. */
  public fun isAtLeast(other: ComRaidLogLevel): Boolean = severity >= other.severity
  override fun equals(other: Any?): Boolean = other is ComRaidLogLevel && other.name == name
  override fun hashCode(): Int = name.hashCode()
  override fun toString(): String = name

  public companion object {
    @JvmField public val NONE: ComRaidLogLevel = ComRaidLogLevel("NONE", 0)

    @JvmField public val ERROR: ComRaidLogLevel = ComRaidLogLevel("ERROR", 1)

    @JvmField public val WARN: ComRaidLogLevel = ComRaidLogLevel("WARN", 2)

    @JvmField public val INFO: ComRaidLogLevel = ComRaidLogLevel("INFO", 3)

    @JvmField public val DEBUG: ComRaidLogLevel = ComRaidLogLevel("DEBUG", 4)
  }
}

/** Opaque handle returned when registering a listener. */
public class ComRaidListenerToken private constructor() {
  internal companion object {
    fun create() = ComRaidListenerToken()
  }
}

/**
 * A final (post-retry) SDK operation failure. Contains no message, stack trace, token or
 * identifier. Not a data class so fields can be added compatibly.
 */
public class ComRaidFailureEvent internal constructor(
  /** Operation wire string, e.g. `register`, `push_receive`. Extensible. */
  public val operation: String,
  /** Error class wire string, e.g. `network`, `http_server`. Extensible. */
  public val errorClass: String,
  /** HTTP status when relevant, else null. */
  public val httpStatus: Int?,
  public val timestampMs: Long,
  public val sdkVersion: String
) {
  override fun toString(): String = "ComRaidFailureEvent(operation=$operation, errorClass=$errorClass, httpStatus=$httpStatus)"
}
