@file:Suppress("DEPRECATION") // reads alarm fields the shadow only exposes this way

package com.comraid.android

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import com.comraid.android.internal.ComraidAlarmReceiver
import com.comraid.android.internal.ComraidLocalOpenActivity
import com.comraid.android.internal.ComraidNotificationOpenActivity
import com.comraid.android.internal.ComraidNotificationStateReceiver
import com.comraid.android.internal.ComraidScheduler
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemoryJsonBlobStore
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.NotificationScheduler
import com.comraid.android.internal.RemoteMessageMapper
import com.comraid.android.internal.ScheduleStore
import com.comraid.android.internal.ShownStore
import com.comraid.android.internal.TimerStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.models.ComRaidException
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CountdownPinnedTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val manager get() = app.getSystemService(NotificationManager::class.java)
  private val hour = 60 * 60 * 1000L

  @Before
  fun setUp() {
    ComRaid.resetForTests()
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = android.R.drawable.sym_def_app_icon),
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

  private fun ongoing(n: Notification) = n.flags and Notification.FLAG_ONGOING_EVENT != 0

  /** presentNotification posts off the main thread; tests run on it. */
  private fun present(vararg extra: Pair<String, String>, expected: Int = 1) {
    ComRaid.presentNotification(mapOf("cr_title" to "T", "cr_body" to "B", *extra))
    Thread.getAllStackTraces().keys.filter { it.name == "comraid-notification" }.forEach { it.join(5_000) }
    assertEquals(expected, shown().size)
  }

  @Test
  fun event_exposes_options_and_presentNotification_round_trips_them() {
    val event = RemoteMessageMapper.toEvent(mapOf("cr_countdown_ends_at" to "1000", "cr_pinned_until" to "2000"))
    assertEquals(1000L, event.countdownEndsAt)
    assertEquals(2000L, event.pinnedUntil)
    assertTrue(event.data.isEmpty())
    val payload = RemoteMessageMapper.toPayload(event)
    assertEquals("1000", payload["cr_countdown_ends_at"])
    assertEquals("2000", payload["cr_pinned_until"])
  }

  @Test
  fun push_countdown_counts_down_and_times_out() {
    val end = System.currentTimeMillis() + hour
    present("cr_countdown_ends_at" to "$end")
    val n = shown().single()
    assertEquals(end, n.`when`)
    assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertTrue(n.extras.getBoolean("android.chronometerCountDown"))
    assertTrue(n.timeoutAfter in 1..hour)
    assertTrue(!ongoing(n))
  }

  @Test
  fun push_countdown_past_its_end_is_not_shown() {
    present("cr_countdown_ends_at" to "${System.currentTimeMillis() - 1}", expected = 0)
  }

  @Test
  fun push_pinned_is_ongoing_and_countdown_end_replaces_pinned_limit() {
    val now = System.currentTimeMillis()
    present("cr_countdown_ends_at" to "${now + hour}", "cr_pinned_until" to "${now + 8 * hour}")
    val n = shown().single()
    assertTrue(ongoing(n))
    assertTrue(n.timeoutAfter <= hour)
  }

  @Test
  fun removeNotification_removes_by_delivery_id_even_with_a_thread() {
    present("cr_delivery_id" to "d-1", "cr_thread_id" to "order")
    ComRaid.removeNotification("other")
    assertEquals(1, shown().size)
    ComRaid.removeNotification("d-1")
    assertTrue(shown().isEmpty())
  }

  @Test
  fun startTimer_showCountdown_shows_pause_removes_resume_restores_cancel_removes() {
    ComRaid.startTimer(ComRaidNotification("t", "Tea", "Done"), hour, showCountdown = true)
    assertTrue(shown().single().extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertTrue(ComRaid.timers().single().showCountdown)
    ComRaid.pauseTimer("t")
    assertTrue(shown().isEmpty())
    ComRaid.resumeTimer("t")
    assertEquals(1, shown().size)
    ComRaid.cancelTimer("t")
    assertTrue(shown().isEmpty())
    assertTrue(ShownStore(app).all().isEmpty())
  }

  @Test
  fun countdown_over_24h_and_bad_pinned_duration_are_rejected() {
    assertThrows(ComRaidException.InvalidSchedule::class.java) {
      ComRaid.startTimer(ComRaidNotification("t", "T", "B"), 24 * hour + 1, showCountdown = true)
    }
    assertThrows(ComRaidException.InvalidSchedule::class.java) {
      ComRaid.startTimer(ComRaidNotification("t", "T", "B", pinned = true, pinnedDurationMillis = 25 * hour), hour)
    }
    assertTrue(ComRaid.timers().isEmpty())
  }

  @Test
  fun due_alarm_replaces_countdown_with_ordinary_notification() {
    ComRaid.startTimer(ComRaidNotification("t", "Tea", "Done"), hour, showCountdown = true)
    fire("t", pinned = false)
    val n = shown().single()
    assertTrue(!n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    assertTrue(ShownStore(app).all().isEmpty())
  }

  @Test
  fun pinned_local_survives_restore_and_cancel_removes_it() {
    fire("p", pinned = true)
    assertTrue(ongoing(shown().single()))
    manager.cancelAll() // reboot
    ComRaid.restoreForTests()
    assertTrue(ongoing(shown().single()))
    ComRaid.cancel("p")
    assertTrue(shown().isEmpty())
    ComRaid.restoreForTests()
    assertTrue(shown().isEmpty())
  }

  @Test
  fun running_countdown_survives_restore() {
    ComRaid.startTimer(ComRaidNotification("t", "Tea", "Done"), hour, showCountdown = true)
    manager.cancelAll()
    ComRaid.restoreForTests()
    assertTrue(shown().single().extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
  }

  @Test
  fun dismissed_pinned_local_is_not_reposted() {
    fire("p", pinned = true)
    assertNotNull(shown().single().deleteIntent)
    ComraidNotificationStateReceiver().onReceive(
      app,
      Intent(ComraidNotificationStateReceiver.ACTION_DISMISSED).putExtra(ComraidScheduler.EXTRA_ID, "p")
    )
    manager.cancelAll()
    ComRaid.restoreForTests()
    assertTrue(shown().isEmpty())
    assertNull(ShownStore(app).get("p"))
  }

  @Test
  fun pinned_options_are_persisted_with_schedules_and_timers() {
    val notification = ComRaidNotification("a", "T", "B", pinned = true, pinnedDurationMillis = hour)
    ComRaid.startTimer(notification, hour)
    assertEquals(notification, ComRaid.timers().single().notification)
    assertEquals(notification, ComRaid.pendingSchedules().single().notification)
  }

  @Test
  fun pinned_push_body_tap_auto_cancels() {
    present("cr_pinned_until" to "${System.currentTimeMillis() + hour}")
    val n = shown().single()
    assertTrue(n.flags and Notification.FLAG_AUTO_CANCEL != 0)
    assertNotNull(n.contentIntent)
  }

  @Test
  fun pinned_push_action_button_removes_it() {
    presentWithAction("cr_pinned_until" to "${System.currentTimeMillis() + hour}")
    tap(shown().single().actions.single().actionIntent, ComraidNotificationOpenActivity::class.java)
    assertTrue(shown().isEmpty())
  }

  @Test
  fun pinned_threaded_push_action_button_removes_it() {
    presentWithAction("cr_pinned_until" to "${System.currentTimeMillis() + hour}", "cr_thread_id" to "order")
    tap(shown().single().actions.single().actionIntent, ComraidNotificationOpenActivity::class.java)
    assertTrue(shown().isEmpty())
  }

  @Test
  fun ordinary_push_action_button_leaves_removal_to_the_host() {
    presentWithAction()
    tap(shown().single().actions.single().actionIntent, ComraidNotificationOpenActivity::class.java)
    assertEquals(1, shown().size)
  }

  @Test
  fun pinned_local_body_tap_removes_and_forgets_it() {
    fire("p", pinned = true)
    tap(shown().single().contentIntent, ComraidLocalOpenActivity::class.java)
    assertTrue(shown().isEmpty())
    assertNull(ShownStore(app).get("p"))
    ComRaid.restoreForTests()
    assertTrue(shown().isEmpty())
  }

  @Test
  fun local_countdown_body_tap_removes_and_forgets_it() {
    ComRaid.startTimer(ComRaidNotification("t", "Tea", "Done"), hour, showCountdown = true)
    tap(shown().single().contentIntent, ComraidLocalOpenActivity::class.java)
    assertTrue(shown().isEmpty())
    assertNull(ShownStore(app).get("t"))
  }

  @Test
  @Config(sdk = [25])
  fun below_android_8_an_alarm_expires_a_pinned_push() {
    val until = System.currentTimeMillis() + hour
    present("cr_pinned_until" to "$until", "cr_thread_id" to "order")
    val alarm = alarms().single()
    assertEquals(until, alarm.triggerAtTime)
    expire(alarm)
    assertTrue(shown().isEmpty())
  }

  @Test
  @Config(sdk = [25])
  fun below_android_8_an_alarm_expires_and_forgets_a_pinned_local() {
    fire("p", pinned = true)
    expire(alarms().single())
    assertTrue(shown().isEmpty())
    assertNull(ShownStore(app).get("p"))
  }

  @Test
  @Config(sdk = [25])
  fun below_android_8_cancel_drops_the_expiry_alarm() {
    fire("p", pinned = true)
    ComRaid.cancel("p")
    assertTrue(alarms().isEmpty())
  }

  @Test
  @Config(sdk = [25])
  fun below_android_8_an_ordinary_replacement_drops_the_expiry_alarm() {
    fire("p", pinned = true)
    fire("p", pinned = false)
    assertTrue(alarms().isEmpty())
  }

  private fun presentWithAction(vararg extra: Pair<String, String>) =
    present("cr_delivery_id" to "d-1", "cr_actions" to """[{"id":"ok","text":"OK"}]""", *extra)

  /** Runs the trampoline activity a notification tap would start. */
  private fun <T : Activity> tap(pending: PendingIntent, activity: Class<T>) {
    val intent = shadowOf(pending).savedIntent
    assertEquals(activity.name, intent.component?.className)
    Robolectric.buildActivity(activity, intent).create()
  }

  private fun alarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    .filter { shadowOf(it.operation).savedIntent.action == ComraidNotificationStateReceiver.ACTION_EXPIRE }

  private fun expire(alarm: ShadowAlarmManager.ScheduledAlarm) =
    ComraidNotificationStateReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)

  private fun fire(id: String, pinned: Boolean) {
    ComraidAlarmReceiver().onReceive(
      app,
      Intent()
        .putExtra(ComraidScheduler.EXTRA_ID, id)
        .putExtra(ComraidScheduler.EXTRA_TITLE, "T")
        .putExtra(ComraidScheduler.EXTRA_BODY, "B")
        .putExtra(ComraidScheduler.EXTRA_CHANNEL_ID, "comraid.general")
        .putExtra(ComraidScheduler.EXTRA_SMALL_ICON, android.R.drawable.sym_def_app_icon)
        .putExtra(ComraidScheduler.EXTRA_PINNED, pinned)
    )
  }
}
