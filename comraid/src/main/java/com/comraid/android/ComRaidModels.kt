package com.comraid.android

/**
 * SDK configuration. Create it with the constructor or [Builder].
 *
 * This is deliberately not a `data class`: it will gain options over time, and a data class would
 * expose `copy` and `componentN` whose shape changes with every new field. New options are added
 * with defaults and are settable through [Builder]; the existing constructor stays as it is.
 */
class ComRaidConfiguration(
  /** Publishable App ID (`cr_app_…`). Required for mobile API authentication. */
  val appId: String,
  /** API base URL. Defaults to the hosted ComRaid API. */
  val apiBaseUrl: String = DEFAULT_API_BASE_URL,
  val defaultChannelId: String = "comraid.general",
  val defaultChannelName: String = "General",
  val smallIconResourceId: Int,
  /**
   * When true (default), non–data-only Notifications are shown by the SDK while the app is
   * in the foreground. Set false to handle alerts only via receive listeners / `onMessage`.
   */
  val displayForegroundNotifications: Boolean = true,
  /** Optional ARGB accent colour for SDK-drawn notifications (small icon and action tint). */
  val accentColor: Int? = null,
) {
  /** Returns a [Builder] pre-filled with this configuration (replacement for `copy`). */
  fun toBuilder(): Builder = Builder(appId, smallIconResourceId)
    .apiBaseUrl(apiBaseUrl)
    .defaultChannelId(defaultChannelId)
    .defaultChannelName(defaultChannelName)
    .displayForegroundNotifications(displayForegroundNotifications)
    .accentColor(accentColor)

  override fun equals(other: Any?): Boolean =
    other is ComRaidConfiguration &&
      appId == other.appId &&
      apiBaseUrl == other.apiBaseUrl &&
      defaultChannelId == other.defaultChannelId &&
      defaultChannelName == other.defaultChannelName &&
      smallIconResourceId == other.smallIconResourceId &&
      displayForegroundNotifications == other.displayForegroundNotifications &&
      accentColor == other.accentColor

  override fun hashCode(): Int {
    var result = appId.hashCode()
    result = 31 * result + apiBaseUrl.hashCode()
    result = 31 * result + defaultChannelId.hashCode()
    result = 31 * result + defaultChannelName.hashCode()
    result = 31 * result + smallIconResourceId
    result = 31 * result + displayForegroundNotifications.hashCode()
    result = 31 * result + (accentColor ?: 0)
    return result
  }

  override fun toString(): String =
    "ComRaidConfiguration(appId=$appId, apiBaseUrl=$apiBaseUrl, defaultChannelId=$defaultChannelId, " +
      "defaultChannelName=$defaultChannelName, smallIconResourceId=$smallIconResourceId, " +
      "displayForegroundNotifications=$displayForegroundNotifications, accentColor=$accentColor)"

  class Builder(private val appId: String, private val smallIconResourceId: Int) {
    private var apiBaseUrl: String = DEFAULT_API_BASE_URL
    private var defaultChannelId: String = "comraid.general"
    private var defaultChannelName: String = "General"
    private var displayForegroundNotifications: Boolean = true
    private var accentColor: Int? = null

    fun apiBaseUrl(value: String) = apply { apiBaseUrl = value }
    fun defaultChannelId(value: String) = apply { defaultChannelId = value }
    fun defaultChannelName(value: String) = apply { defaultChannelName = value }
    fun displayForegroundNotifications(value: Boolean) = apply { displayForegroundNotifications = value }
    fun accentColor(value: Int?) = apply { accentColor = value }

    fun build(): ComRaidConfiguration = ComRaidConfiguration(
      appId = appId,
      apiBaseUrl = apiBaseUrl,
      defaultChannelId = defaultChannelId,
      defaultChannelName = defaultChannelName,
      smallIconResourceId = smallIconResourceId,
      displayForegroundNotifications = displayForegroundNotifications,
      accentColor = accentColor,
    )
  }

  companion object {
    const val DEFAULT_API_BASE_URL = "https://api.comraid.io"
  }
}

/** A Live activity that is showing on this device as an ongoing live update. */
data class ComRaidLiveActivity(
  /** Your own activity id, the same one used in the ComRaid API. */
  val id: String,
  /** The activity type given when it was started, for example `delivery`. */
  val type: String,
)

data class ComRaidNotification(
  val id: String,
  val title: String,
  val body: String,
  val channelId: String? = null,
  val data: Map<String, String> = emptyMap(),
  /**
   * Pinned Notification: ongoing until it is tapped, [pinnedDurationMillis] passes or your app
   * cancels it. Best effort: Android 14+ lets the user swipe it away in most cases.
   */
  val pinned: Boolean = false,
  /** How long a [pinned] notification stays once shown. Default 8 hours, at most 24 hours. */
  val pinnedDurationMillis: Long = DEFAULT_PINNED_DURATION_MILLIS,
) {
  companion object {
    const val DEFAULT_PINNED_DURATION_MILLIS: Long = 8 * 60 * 60 * 1000L
    const val MAX_PINNED_DURATION_MILLIS: Long = 24 * 60 * 60 * 1000L
  }
}

enum class SchedulePrecision { INEXACT, EXACT }

enum class FallbackPolicy { FAIL, USE_INEXACT }

data class ComRaidScheduleRequest(
  val notification: ComRaidNotification,
  val triggerAtMillis: Long,
  val precision: SchedulePrecision = SchedulePrecision.INEXACT,
  val fallbackPolicy: FallbackPolicy = FallbackPolicy.FAIL,
)

data class ComRaidScheduleResult(
  val id: String,
  val requestedPrecision: SchedulePrecision,
  val appliedPrecision: SchedulePrecision,
  val triggerAtMillis: Long,
  val fallbackReason: String? = null,
)

enum class TimerState { RUNNING, PAUSED, CANCELLED, COMPLETED }

/**
 * Local countdown timer (device Local notification). Not a Message / Delivery.
 * Survives reboot via durable store; [RUNNING] timers are re-armed on boot.
 */
data class ComRaidTimer(
  val id: String,
  val notification: ComRaidNotification,
  val state: TimerState,
  val targetAtMillis: Long?,
  val remainingDurationMillis: Long,
  val precision: SchedulePrecision = SchedulePrecision.INEXACT,
  val fallbackPolicy: FallbackPolicy = FallbackPolicy.FAIL,
  /** True when the running timer shows a live countdown notification. */
  val showCountdown: Boolean = false,
)

data class ComRaidCapabilities(
  val notificationsEnabled: Boolean,
  val exactAlarmsAvailable: Boolean,
)

/**
 * Subscription / Contact Properties sent on register, token refresh, and session.
 * The SDK fills these automatically; [ComRaid.setDeviceProperties] overrides
 * individual fields (non-null wins) for the next outbound call.
 */
data class DeviceProperties(
  val appVersion: String? = null,
  val sdkVersion: String? = null,
  val model: String? = null,
  val os: String? = null,
  val osVersion: String? = null,
  val locale: String? = null,
  val timezone: String? = null,
  val language: String? = null,
  val country: String? = null,
  val extras: Map<String, Any?> = emptyMap(),
)

/**
 * Errors thrown by the SDK. Deliberately not `sealed`: new kinds will be added in minor releases,
 * so always end a `when` over a [ComRaidException] with an `else` branch. The constructor is
 * internal; only the SDK creates these.
 */
abstract class ComRaidException internal constructor(message: String) : IllegalStateException(message) {
  class NotConfigured : ComRaidException("ComRaid.configure must be called first")
  class NotReady : ComRaidException("Subscription is not ready; grant notification permission and register first")
  class InvalidSchedule(message: String) : ComRaidException(message)
  class ExactAlarmUnavailable : ComRaidException("Exact alarm access is unavailable")
  class TimerNotFound : ComRaidException("Timer not found")
  class TimerNotPaused : ComRaidException("Timer is not in the expected pause/resume state")
  class ApiError(message: String) : ComRaidException(message) {
    /** HTTP status of the failed exchange, when there was one. SDK-internal (diagnostics only). */
    internal var httpStatus: Int? = null
      private set

    /** Wire error class of the failure, when known. SDK-internal (diagnostics only). */
    internal var errorClass: String? = null
      private set

    internal constructor(message: String, httpStatus: Int?, errorClass: String?) : this(message) {
      this.httpStatus = httpStatus
      this.errorClass = errorClass
    }
  }
}
