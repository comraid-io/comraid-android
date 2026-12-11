@file:Suppress("DEPRECATION") // contentView is the only way to see a custom layout on a posted notification

package com.comraid.android

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import com.comraid.android.internal.ComraidAlarmReceiver
import com.comraid.android.internal.ComraidNotificationStateReceiver
import com.comraid.android.internal.ComraidScheduler
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.NotificationScheduler
import com.comraid.android.internal.ScheduleStore
import com.comraid.android.internal.SdkConfigStore
import com.comraid.android.internal.ShownStore
import com.comraid.android.internal.TimerStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import com.comraid.android.models.CountdownStyle
import com.comraid.android.models.TimerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RightSideCountdownTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val manager get() = app.getSystemService(NotificationManager::class.java)
  private var now = System.currentTimeMillis()

  @Before
  fun setUp() {
    ComRaid.resetForTests()
    app.getSharedPreferences("comraid.shown", 0).edit().clear().commit()
    app.getSharedPreferences("comraid.timers", 0).edit().clear().commit()
    val configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = android.R.drawable.sym_def_app_icon)
    SdkConfigStore(app).save(configuration)
    ComRaid.configureForTests(
      configuration = configuration,
      transport = object : HttpTransport {
        override fun execute(request: HttpRequest): HttpResponse = HttpResponse(200, "{}")
      },
      tokenProvider = object : TokenProvider {
        override fun currentToken() = "token"
      },
      subscriptionStore = InMemorySubscriptionStore(),
      scheduleStore = ScheduleStore(app),
      timerStore = TimerStore(app),
      scheduler = object : NotificationScheduler {
        override fun schedule(request: ComRaidScheduleRequest, configuration: ComRaidConfiguration) =
          ComRaidScheduleResult(request.notification.id, request.precision, request.precision, request.triggerAtMillis)

        override fun cancel(id: String) = Unit
      },
      clock = { now },
      context = app
    )
  }

  private fun start(durationMillis: Long) = ComRaid.startTimer(
    ComRaidNotification(id = "sale", title = "Sale", body = "Ends soon"),
    durationMillis = durationMillis,
    showCountdown = true,
    countdownStyle = CountdownStyle.RIGHT_SIDE
  )

  private fun shown(): List<Notification> = shadowOf(manager).allNotifications

  /** What the system sends when its time limit removes a notification, or the user swipes it. */
  private fun dismissed() = ComraidNotificationStateReceiver().onReceive(
    app,
    Intent(ComraidNotificationStateReceiver.ACTION_DISMISSED).putExtra(ComraidScheduler.EXTRA_ID, "sale")
  )

  @Test
  fun running_countdown_uses_the_custom_layout_and_no_header_chronometer() {
    start(60_000)
    val n = shown().single()
    assertNotNull(n.contentView)
    assertTrue(!n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertEquals(60_000L, n.timeoutAfter)
  }

  @Test
  fun at_zero_it_stays_with_no_time_limit_and_can_then_be_swiped_away() {
    // Already past its end: what the receiver sees when the system's limit fires.
    start(60_000)
    val entry = ShownStore(app).get("sale")!!
    ShownStore(app).put(entry.copy(countdownEndsAt = System.currentTimeMillis() - 10, expiresAt = System.currentTimeMillis() - 10))
    manager.cancelAll()

    dismissed()

    assertEquals(0L, shown().single().timeoutAfter)
    assertTrue(ShownStore(app).get("sale")!!.finished)
    assertEquals(TimerState.COMPLETED, ComRaid.timers().single().state)

    dismissed()
    assertNull(ShownStore(app).get("sale"))
  }

  @Test
  fun a_pinned_countdown_keeps_a_time_limit_after_zero() {
    ComRaid.startTimer(
      ComRaidNotification(id = "sale", title = "Sale", body = "Ends soon", pinned = true, pinnedDurationMillis = 3_600_000),
      durationMillis = 60_000,
      showCountdown = true,
      countdownStyle = CountdownStyle.RIGHT_SIDE
    )
    val entry = ShownStore(app).get("sale")!!
    ShownStore(app).put(entry.copy(countdownEndsAt = System.currentTimeMillis() - 10, expiresAt = System.currentTimeMillis() - 10))
    manager.cancelAll()

    dismissed()
    assertTrue(shown().single().timeoutAfter in 1..3_600_000L)

    // The limit passing removes it for good.
    dismissed()
    assertNull(ShownStore(app).get("sale"))
  }

  @Test
  fun swiping_it_before_zero_forgets_it_and_the_alarm_posts_nothing() {
    start(3_600_000)
    dismissed()
    manager.cancelAll()

    ComraidAlarmReceiver().onReceive(app, Intent().putExtra(ComraidScheduler.EXTRA_ID, "sale"))

    assertTrue(shown().isEmpty())
    assertEquals(TimerState.COMPLETED, ComRaid.timers().single().state)
  }

  @Test
  fun restore_after_the_end_shows_it_at_zero_and_no_second_notification() {
    start(60_000)
    val entry = ShownStore(app).get("sale")!!
    ShownStore(app).put(entry.copy(countdownEndsAt = System.currentTimeMillis() - 10, expiresAt = System.currentTimeMillis() - 10))
    manager.cancelAll()
    now = System.currentTimeMillis() + 120_000

    ComRaid.restoreForTests()

    assertEquals(1, shown().size)
    assertTrue(ShownStore(app).get("sale")!!.finished)
  }
}
