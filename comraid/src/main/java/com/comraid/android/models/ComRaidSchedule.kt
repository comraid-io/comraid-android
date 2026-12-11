@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

public enum class SchedulePrecision { INEXACT, EXACT }

public enum class FallbackPolicy { FAIL, USE_INEXACT }

public data class ComRaidScheduleRequest(
  val notification: ComRaidNotification,
  val triggerAtMillis: Long,
  val precision: SchedulePrecision = SchedulePrecision.INEXACT,
  val fallbackPolicy: FallbackPolicy = FallbackPolicy.FAIL
)

public data class ComRaidScheduleResult(
  val id: String,
  val requestedPrecision: SchedulePrecision,
  val appliedPrecision: SchedulePrecision,
  val triggerAtMillis: Long,
  val fallbackReason: String? = null
)
