@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

/** Where a Countdown Notification draws its timer. */
public enum class CountdownStyle {
  /** In the notification header. The notification is removed when it reaches zero. */
  TOP,

  /**
   * To the right of the title and body. It stays at 00:00 until the user taps or swipes it away.
   * Android 6 cannot count down: it shows the end time instead.
   */
  RIGHT_SIDE
}

public enum class TimerState { RUNNING, PAUSED, CANCELLED, COMPLETED }

public data class ComRaidTimer(
  val id: String,
  val notification: ComRaidNotification,
  val state: TimerState,
  val targetAtMillis: Long?,
  val remainingDurationMillis: Long,
  val precision: SchedulePrecision = SchedulePrecision.INEXACT,
  val fallbackPolicy: FallbackPolicy = FallbackPolicy.FAIL,

  /** True when the running timer shows a live countdown notification. */
  val showCountdown: Boolean = false,
  val countdownStyle: CountdownStyle = CountdownStyle.TOP
)
