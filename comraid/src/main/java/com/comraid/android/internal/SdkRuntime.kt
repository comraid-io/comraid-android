package com.comraid.android.internal

import com.comraid.android.ComRaidConfiguration
import com.comraid.android.models.DeviceProperties

/** Everything the SDK needs once it is configured. */
internal data class SdkRuntime(
  val configuration: ComRaidConfiguration,
  val scheduleStore: ScheduleStore?,
  val timerStore: TimerStore?,
  val scheduler: NotificationScheduler?,
  val subscriptionStore: SubscriptionStore,
  val api: MobileApiClient,
  val tokenProvider: TokenProvider,
  val ackQueue: AckQueue,
  val deviceProperties: DeviceProperties?,
  val externalUserId: String?,
  val deviceInfoProvider: DeviceInfoProvider,
  val sessionTracker: SessionTracker,
  val inApp: InAppMessageManager
)
