@file:Suppress("DEPRECATION") // contentView is the only way to see a custom layout on a posted notification

package com.comraid.android

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import com.comraid.android.internal.ComraidNotificationOpenActivity
import com.comraid.android.internal.ComraidNotificationStateReceiver
import com.comraid.android.internal.ComraidScheduler
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemoryJsonBlobStore
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.LocalNotifications
import com.comraid.android.internal.NotificationScheduler
import com.comraid.android.internal.PushPayload
import com.comraid.android.internal.RemoteNotificationDisplay
import com.comraid.android.internal.ScheduleStore
import com.comraid.android.internal.SdkConfigStore
import com.comraid.android.internal.ShownStore
import com.comraid.android.internal.TimerStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import com.comraid.android.models.CountdownStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A pushed Countdown Notification with `cr_countdown_style: right_side` (ADR 0022). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PushRightSideCountdownTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val manager get() = app.getSystemService(NotificationManager::class.java)
  private val hour = 60 * 60 * 1000L

  @Before
  fun setUp() {
    ComRaid.resetForTests()
    app.getSharedPreferences("comraid.shown", 0).edit().clear().commit()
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
      scheduleStore = ScheduleStore(InMemoryJsonBlobStore()),
      timerStore = TimerStore(InMemoryJsonBlobStore()),
      scheduler = object : NotificationScheduler {
        override fun schedule(request: ComRaidScheduleRequest, configuration: ComRaidConfiguration) =
          ComRaidScheduleResult(request.notification.id, request.precision, request.precision, request.triggerAtMillis)

        override fun cancel(id: String) = Unit
      },
      context = app
    )
  }

  private fun shown(): List<Notification> = shadowOf(manager).allNotifications

  private fun payload(endsAt: Long, vararg extra: Pair<String, String>) = mapOf(
    "cr_delivery_id" to "delivery-1",
    "cr_title" to "Sale",
    "cr_body" to "Ends soon",
    "cr_countdown_ends_at" to "$endsAt",
    "cr_countdown_style" to "right_side",
    *extra
  )

  /** What an FCM alert push does: the display code gets the raw data. It posts off the main thread; tests run on it. */
  private fun present(data: Map<String, String>) {
    RemoteNotificationDisplay.show(app, SdkConfigStore(app).load()!!, data)
    Thread.getAllStackTraces().keys.filter { it.name == "comraid-notification" }.forEach { it.join(5_000) }
  }

  private fun dismissed() = ComraidNotificationStateReceiver().onReceive(
    app,
    Intent(ComraidNotificationStateReceiver.ACTION_DISMISSED).putExtra(ComraidScheduler.EXTRA_ID, "delivery-1")
  )

  /** The moment the system's time limit removes it: the end has passed and the notification is gone. */
  private fun reachZero() {
    val entry = ShownStore(app).get("delivery-1")!!
    val past = System.currentTimeMillis() - 10
    ShownStore(app).put(entry.copy(countdownEndsAt = past, expiresAt = past))
    manager.cancelAll()
    dismissed()
  }

  @Test
  fun the_style_is_read_from_the_push_and_defaults_to_top() {
    assertEquals(CountdownStyle.RIGHT_SIDE, PushPayload.display(mapOf("cr_countdown_style" to "right_side")).countdownStyle)
    assertEquals(CountdownStyle.RIGHT_SIDE, PushPayload.display(mapOf("cr_countdown_style" to " RIGHT_SIDE ")).countdownStyle)
    assertEquals(CountdownStyle.TOP, PushPayload.display(mapOf("cr_countdown_style" to "top")).countdownStyle)
    // A newer server must never break an older app.
    assertEquals(CountdownStyle.TOP, PushPayload.display(mapOf("cr_countdown_style" to "diagonal")).countdownStyle)
    assertEquals(CountdownStyle.TOP, PushPayload.display(mapOf("cr_title" to "T")).countdownStyle)
    assertTrue("cr_countdown_style" in PushPayload.reservedKeys)
  }

  @Test
  fun a_right_side_push_draws_the_timer_on_the_right_and_not_in_the_header() {
    present(payload(System.currentTimeMillis() + hour))

    val n = shown().single()
    assertNotNull(n.contentView)
    assertTrue(!n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertTrue(n.timeoutAfter in 1..hour)

    val tracked = ShownStore(app).get("delivery-1")!!
    assertEquals(CountdownStyle.RIGHT_SIDE, tracked.countdownStyle)
    assertEquals("delivery-1", tracked.remoteData!!["cr_delivery_id"])
  }

  @Test
  fun a_top_style_push_is_unchanged() {
    present(payload(System.currentTimeMillis() + hour, "cr_countdown_style" to "top"))

    val n = shown().single()
    assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertTrue(n.extras.getBoolean("android.chronometerCountDown"))
    assertNull(ShownStore(app).get("delivery-1"))
  }

  @Test
  fun a_style_without_a_countdown_changes_nothing() {
    present(mapOf("cr_title" to "T", "cr_body" to "B", "cr_countdown_style" to "right_side"))

    assertNull(shown().single().contentView)
    assertTrue(ShownStore(app).all().isEmpty())
  }

  @Test
  fun at_zero_it_rests_with_no_time_limit_still_a_push_and_can_then_be_swiped_away() {
    present(payload(System.currentTimeMillis() + hour))

    reachZero()

    val rested = shown().single()
    assertEquals(0L, rested.timeoutAfter)
    assertEquals("delivery-1", rested.extras.getString("comraid.deliveryId"))
    assertTrue(ShownStore(app).get("delivery-1")!!.finished)

    // Its tap is a push open, not a local one, so the opened report and deep link still happen.
    val tap = shadowOf(rested.contentIntent).savedIntent
    assertEquals(ComraidNotificationOpenActivity::class.java.name, tap.component?.className)

    dismissed()
    assertNull(ShownStore(app).get("delivery-1"))
  }

  @Test
  fun a_pinned_push_keeps_a_time_limit_after_zero() {
    present(payload(System.currentTimeMillis() + hour, "cr_pinned_until" to "${System.currentTimeMillis() + 8 * hour}"))

    reachZero()

    assertTrue(shown().single().timeoutAfter in 1..(8 * hour))
  }

  @Test
  fun swiping_it_before_zero_forgets_it() {
    present(payload(System.currentTimeMillis() + hour))

    dismissed()

    assertNull(ShownStore(app).get("delivery-1"))
  }

  @Test
  fun tapping_it_forgets_it_so_a_reboot_does_not_bring_it_back() {
    present(payload(System.currentTimeMillis() + hour))
    val tap = shadowOf(shown().single().contentIntent as PendingIntent).savedIntent

    Robolectric.buildActivity(ComraidNotificationOpenActivity::class.java, tap).create()

    assertNull(ShownStore(app).get("delivery-1"))
  }

  @Test
  fun a_right_side_push_after_a_reboot_comes_back_running_then_at_zero() {
    present(payload(System.currentTimeMillis() + hour))
    manager.cancelAll()

    LocalNotifications.restore(app, SdkConfigStore(app).load()!!, System.currentTimeMillis())

    val n = shown().single()
    assertNotNull(n.contentView)
    assertEquals("delivery-1", n.extras.getString("comraid.deliveryId"))
  }
}
