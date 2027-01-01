@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

/**
 * Errors thrown by the SDK. New kinds can be added in later releases, so end a `when` over this
 * type with an `else` branch.
 */
public abstract class ComRaidException internal constructor(message: String) : IllegalStateException(message) {
  public class NotConfigured : ComRaidException("ComRaid.configure must be called first")
  public class NotReady : ComRaidException("Subscription is not ready; grant notification permission and register first")
  public class InvalidSchedule(message: String) : ComRaidException(message)
  public class ExactAlarmUnavailable : ComRaidException("Exact alarm access is unavailable")
  public class TimerNotFound : ComRaidException("Timer not found")
  public class TimerNotPaused : ComRaidException("Timer is not in the expected pause/resume state")
  public class ApiError(message: String) : ComRaidException(message) {
    /** HTTP status of the failed exchange, when there was one. SDK-internal (diagnostics only). */
    internal var httpStatus: Int? = null
      private set

    /** Wire error class of the failure, when known. SDK-internal (diagnostics only). */
    internal var errorClass: String? = null
      private set

    /** `error.code` of the server's answer, when it sent one. SDK-internal. */
    internal var serverCode: String? = null
      private set

    internal constructor(message: String, httpStatus: Int?, errorClass: String?, serverCode: String? = null) : this(message) {
      this.httpStatus = httpStatus
      this.errorClass = errorClass
      this.serverCode = serverCode
    }
  }
}
