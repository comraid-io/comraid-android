package com.comraid.android.internal

import android.content.Context
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.models.ComRaidException
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import com.comraid.android.models.ComRaidTimer
import com.comraid.android.models.CountdownStyle
import com.comraid.android.models.FallbackPolicy
import com.comraid.android.models.SchedulePrecision
import com.comraid.android.models.TimerState

/** Local notifications and timers: scheduling them, and putting them back after a restart. */
internal class LocalSchedules(
  private val runtime: SdkRuntime,
  private val context: () -> Context?,
  private val clock: () -> Long,
  /** Test seam: observes overdue notifications instead of posting them. */
  private val dueNotifier: ((ComRaidNotification, String, Int, Long) -> Unit)?
) {
  private val configuration get() = runtime.configuration
  private val scheduler get() = runtime.scheduler ?: throw ComRaidException.NotConfigured()
  private val scheduleStore get() = runtime.scheduleStore ?: throw ComRaidException.NotConfigured()
  private val timerStore get() = runtime.timerStore ?: throw ComRaidException.NotConfigured()

  fun schedule(request: ComRaidScheduleRequest): ComRaidScheduleResult {
    val scheduler = scheduler
    val store = scheduleStore
    validateContent(request.notification)
    validatePinned(request.notification)
    if (request.triggerAtMillis <= clock()) {
      throw ComRaidException.InvalidSchedule("triggerAtMillis must be in the future")
    }
    val result = scheduler.schedule(request, configuration)
    store.put(request.copy(precision = result.appliedPrecision))
    return result
  }

  fun startTimer(
    notification: ComRaidNotification,
    durationMillis: Long,
    precision: SchedulePrecision,
    fallbackPolicy: FallbackPolicy,
    showCountdown: Boolean,
    countdownStyle: CountdownStyle
  ): ComRaidScheduleResult {
    val timers = timerStore
    val result = schedule(
      ComRaidScheduleRequest(
        notification = notification,
        triggerAtMillis = clock() + durationMillis,
        precision = precision,
        fallbackPolicy = fallbackPolicy
      )
    )
    timers.put(
      ComRaidTimer(
        id = notification.id,
        notification = notification,
        state = TimerState.RUNNING,
        targetAtMillis = result.triggerAtMillis,
        remainingDurationMillis = durationMillis,
        precision = precision,
        fallbackPolicy = fallbackPolicy,
        showCountdown = showCountdown,
        countdownStyle = countdownStyle
      )
    )
    if (showCountdown) {
      showCountdown(notification, result.triggerAtMillis, countdownStyle)
    } else {
      removeCountdown(notification.id)
    }
    return result
  }

  fun pauseTimer(id: String): ComRaidTimer {
    val scheduler = scheduler
    val schedules = scheduleStore
    val timers = timerStore
    val existing = timers.all().firstOrNull { it.id == id }
      ?: throw ComRaidException.TimerNotFound()
    if (existing.state != TimerState.RUNNING || existing.targetAtMillis == null) {
      throw ComRaidException.TimerNotPaused()
    }
    val paused = existing.copy(
      state = TimerState.PAUSED,
      targetAtMillis = null,
      remainingDurationMillis = maxOf(0L, existing.targetAtMillis - clock())
    )
    scheduler.cancel(id)
    schedules.remove(id)
    timers.put(paused)
    removeCountdown(id)
    return paused
  }

  fun resumeTimer(id: String): ComRaidTimer {
    val timers = timerStore
    val existing = timers.all().firstOrNull { it.id == id }
      ?: throw ComRaidException.TimerNotFound()
    if (existing.state != TimerState.PAUSED) throw ComRaidException.TimerNotPaused()
    val remaining = maxOf(existing.remainingDurationMillis, MIN_RESUME_MILLIS)
    val result = schedule(
      ComRaidScheduleRequest(
        notification = existing.notification,
        triggerAtMillis = clock() + remaining,
        precision = existing.precision,
        fallbackPolicy = existing.fallbackPolicy
      )
    )
    val resumed = existing.copy(
      state = TimerState.RUNNING,
      targetAtMillis = result.triggerAtMillis,
      remainingDurationMillis = remaining
    )
    timers.put(resumed)
    if (resumed.showCountdown) showCountdown(resumed.notification, result.triggerAtMillis, resumed.countdownStyle)
    return resumed
  }

  fun cancelTimer(id: String) {
    val scheduler = scheduler
    val schedules = scheduleStore
    val timers = timerStore
    scheduler.cancel(id)
    schedules.remove(id)
    removeCountdown(id)
    markCancelled(timers, id)
  }

  fun timers(): List<ComRaidTimer> = timerStore.all()

  /** Cancels a pending notification or timer and removes it if it is already showing. */
  fun cancel(id: String) {
    val scheduler = scheduler
    val store = scheduleStore
    scheduler.cancel(id)
    store.remove(id)
    context()?.let { LocalNotifications.remove(it, id) }
    runtime.timerStore?.let { markCancelled(it, id) }
  }

  fun pending(): List<ComRaidScheduleRequest> = scheduleStore.all()

  /** One diagnostics outcome per run: failure when any step failed. */
  fun restore() {
    val reporter = Diag.forContext(context())
    var firstError: Throwable? = null
    val onError: (Throwable) -> Unit = { if (firstError == null) firstError = it }
    try {
      restoreSteps(onError)
    } catch (e: Exception) {
      reporter.throwable(Operations.LOCAL_RESTORE, e)
      throw e
    }
    val error = firstError
    if (error != null) reporter.throwable(Operations.LOCAL_RESTORE, error) else reporter.success(Operations.LOCAL_RESTORE)
  }

  private fun restoreSteps(onError: (Throwable) -> Unit) {
    context()?.let { LocalNotifications.restore(it, configuration, clock()) }
    val store = runtime.scheduleStore ?: return
    val scheduler = runtime.scheduler ?: return
    val now = clock()
    store.all().forEach { request ->
      if (request.triggerAtMillis > now) {
        runCatching { scheduler.schedule(request, configuration) }.onFailure(onError)
      } else {
        // Came due while the device was off (alarms do not survive a reboot): show it now. A
        // normally fired alarm already removed its row, so this cannot double-fire.
        // A right-side countdown is its own ending: nothing more is posted for it.
        if (!restsAtZero(request.notification.id)) showOverdue(request.notification, now, onError)
        store.remove(request.notification.id)
        runtime.timerStore?.markCompleted(request.notification.id)
      }
    }
    // Re-arm running timers if the schedule row was lost but the timer survived reboot.
    val timers = runtime.timerStore ?: return
    timers.all().forEach { timer ->
      if (timer.state != TimerState.RUNNING) return@forEach
      val target = timer.targetAtMillis ?: return@forEach
      if (target <= now) {
        if (!timer.restsAtZero) showOverdue(timer.notification, now, onError)
        timers.markCompleted(timer.id)
        store.remove(timer.id)
        return@forEach
      }
      if (store.all().none { it.notification.id == timer.id }) {
        val request = ComRaidScheduleRequest(
          notification = timer.notification,
          triggerAtMillis = target,
          precision = timer.precision,
          fallbackPolicy = timer.fallbackPolicy
        )
        runCatching {
          val result = scheduler.schedule(request, configuration)
          store.put(request.copy(precision = result.appliedPrecision))
        }.onFailure(onError)
      }
    }
  }

  private fun restsAtZero(id: String): Boolean = runtime.timerStore?.all()?.any { it.id == id && it.restsAtZero } == true

  private fun showOverdue(notification: ComRaidNotification, now: Long, onError: (Throwable) -> Unit) {
    val channelId = notification.channelId ?: configuration.defaultChannelId
    val icon = configuration.smallIconResourceId
    if (dueNotifier != null) {
      dueNotifier.invoke(notification, channelId, icon, now)
      return
    }
    val context = context() ?: return
    if (icon == 0) return
    runCatching { LocalNotifications.showDue(context, notification, channelId, icon, now) }.onFailure(onError)
  }

  private fun markCancelled(timers: TimerStore, id: String) {
    val existing = timers.all().firstOrNull { it.id == id } ?: return
    timers.put(existing.copy(state = TimerState.CANCELLED, targetAtMillis = null))
  }

  private fun showCountdown(notification: ComRaidNotification, endsAtMillis: Long, style: CountdownStyle) {
    val context = context() ?: return
    LocalNotifications.showCountdown(context, configuration, notification, endsAtMillis, clock(), style)
  }

  private fun removeCountdown(id: String) {
    context()?.let { LocalNotifications.removeCountdown(it, id) }
  }

  private fun validatePinned(notification: ComRaidNotification) {
    if (!notification.pinned) return
    if (notification.pinnedDurationMillis !in 1..ComRaidNotification.MAX_PINNED_DURATION_MILLIS) {
      throw ComRaidException.InvalidSchedule("pinnedDurationMillis must be positive and at most 24 hours")
    }
  }

  companion object {
    private const val MIN_RESUME_MILLIS = 100L
    private const val MAX_COUNTDOWN_MILLIS = 24 * 60 * 60 * 1000L
    private const val MAX_ACTIONS = 3

    /** Checked before the SDK is required to be configured. */
    fun validateTimer(durationMillis: Long, showCountdown: Boolean) {
      if (durationMillis <= 0) throw ComRaidException.InvalidSchedule("durationMillis must be positive")
      if (showCountdown && durationMillis > MAX_COUNTDOWN_MILLIS) {
        throw ComRaidException.InvalidSchedule("A countdown can be at most 24 hours")
      }
    }

    /** Fail-fast local content checks for present, schedule, and timers. */
    fun validateContent(notification: ComRaidNotification) {
      if (notification.id.isBlank()) {
        throw ComRaidException.InvalidSchedule("Notification id must not be blank")
      }
      if (notification.title.isBlank()) {
        throw ComRaidException.InvalidSchedule("Notification title must not be blank")
      }
      if (notification.body.isBlank()) {
        throw ComRaidException.InvalidSchedule("Notification body must not be blank")
      }
      if (notification.actions.size > MAX_ACTIONS) {
        throw ComRaidException.InvalidSchedule("A Local notification can have at most 3 actions")
      }
      val seen = mutableSetOf<String>()
      notification.actions.forEach { action ->
        if (action.id.isBlank()) {
          throw ComRaidException.InvalidSchedule("Action id must not be blank")
        }
        if (action.text.isBlank()) {
          throw ComRaidException.InvalidSchedule("Action text must not be blank")
        }
        if (!seen.add(action.id)) {
          throw ComRaidException.InvalidSchedule("Action ids must be unique")
        }
      }
    }
  }
}
