@file:Suppress("DEPRECATION") // reads alarm fields the shadow only exposes this way

package com.comraid.android

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.net.Uri
import com.comraid.android.internal.ComraidAlarmReceiver
import com.comraid.android.internal.ComraidLocalOpenActivity
import com.comraid.android.internal.ComraidScheduler
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemoryJsonBlobStore
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.NotificationScheduler
import com.comraid.android.internal.ScheduleStore
import com.comraid.android.internal.SdkConfigStore
import com.comraid.android.internal.TimerStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.models.ComRaidException
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidNotificationAction
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ComRaidLocalNotificationPresentTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val manager get() = app.getSystemService(NotificationManager::class.java)
  private lateinit var transport: RecordingTransport

  @Before
  fun setUp() {
    configure()
  }

  private fun configure(defaultChannelSound: String = "default") {
    ComRaid.resetForTests()
    transport = RecordingTransport()
    val configuration = ComRaidConfiguration(
      appId = "cr_app_test",
      smallIconResourceId = android.R.drawable.sym_def_app_icon,
      defaultChannelSound = defaultChannelSound
    )
    // Production configure() persists this so omitted local sound can fall back to the SDK default.
    SdkConfigStore(app).save(configuration)
    ComRaid.configureForTests(
      configuration = configuration,
      transport = transport,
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

  @Test
  fun presentLocalNotification_posts_immediately() {
    ComRaid.presentLocalNotification(
      ComRaidNotification(id = "local-now", title = "Hello", body = "World")
    )

    val notification = shown().single()
    assertEquals("Hello", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertEquals("World", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
  }

  @Test
  fun presentLocalNotification_rejects_blank_id_title_or_body() {
    assertThrows(ComRaidException.InvalidSchedule::class.java) {
      ComRaid.presentLocalNotification(ComRaidNotification(id = "", title = "Hello", body = "World"))
    }
    assertThrows(ComRaidException.InvalidSchedule::class.java) {
      ComRaid.presentLocalNotification(ComRaidNotification(id = "local-now", title = " ", body = "World"))
    }
    assertThrows(ComRaidException.InvalidSchedule::class.java) {
      ComRaid.presentLocalNotification(ComRaidNotification(id = "local-now", title = "Hello", body = ""))
    }
    assertEquals(0, shown().size)
  }

  @Test
  fun presentLocalNotification_rejects_invalid_actions() {
    assertThrows(ComRaidException.InvalidSchedule::class.java) {
      ComRaid.presentLocalNotification(
        ComRaidNotification(
          id = "local-now",
          title = "Hello",
          body = "World",
          actions = listOf(
            ComRaidNotificationAction("a", "A"),
            ComRaidNotificationAction("b", "B"),
            ComRaidNotificationAction("c", "C"),
            ComRaidNotificationAction("d", "D")
          )
        )
      )
    }
    assertThrows(ComRaidException.InvalidSchedule::class.java) {
      ComRaid.presentLocalNotification(
        ComRaidNotification(
          id = "local-now",
          title = "Hello",
          body = "World",
          actions = listOf(ComRaidNotificationAction("ok", " "))
        )
      )
    }
    assertEquals(0, shown().size)
  }

  @Test
  fun presentLocalNotification_posts_actions_and_channel() {
    ComRaid.presentLocalNotification(
      ComRaidNotification(
        id = "quiz",
        title = "Ready",
        body = "Start the quiz",
        channelId = "comraid.general",
        actions = listOf(ComRaidNotificationAction("START_QUIZ", "Start Quiz"))
      )
    )

    val notification = shown().single()
    assertEquals("comraid.general", notification.channelId)
    assertEquals(1, notification.actions.size)
    assertEquals("Start Quiz", notification.actions.single().title.toString())
  }

  @Test
  fun presentLocalNotification_omitted_channel_uses_sdk_default() {
    ComRaid.presentLocalNotification(
      ComRaidNotification(id = "local-now", title = "Hello", body = "World")
    )

    assertEquals("comraid.general", shown().single().channelId)
  }

  @Test
  fun presentLocalNotification_reuses_id_to_replace_shown_notification() {
    ComRaid.presentLocalNotification(ComRaidNotification(id = "quiz", title = "Old", body = "First"))
    ComRaid.presentLocalNotification(ComRaidNotification(id = "quiz", title = "New", body = "Second"))

    val notification = shown().single()
    assertEquals("New", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertEquals("Second", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
  }

  @Test
  fun cancel_removes_a_presented_notification() {
    ComRaid.presentLocalNotification(ComRaidNotification(id = "quiz", title = "Ready", body = "Start"))
    assertEquals(1, shown().size)

    ComRaid.cancel("quiz")

    assertTrue(shown().isEmpty())
  }

  @Test
  fun present_body_tap_emits_open_event_without_ack() {
    var opened: RemoteMessageEvent? = null
    ComRaid.addNotificationOpenedListener { opened = it }
    ComRaid.presentLocalNotification(
      ComRaidNotification(
        id = "quiz",
        title = "Ready",
        body = "Start the quiz",
        data = mapOf("screen" to "quiz"),
        actions = listOf(ComRaidNotificationAction("START_QUIZ", "Start Quiz"))
      )
    )

    tap(shown().single().contentIntent)

    assertEquals("Ready", opened?.title)
    assertEquals("Start the quiz", opened?.body)
    assertEquals("quiz", opened?.data?.get("screen"))
    assertNull(opened?.actionId)
    assertNull(opened?.deliveryId)
    assertNull(opened?.attributionToken)
    assertTrue(transport.requests.none { it.path.contains("/opened") })
  }

  @Test
  fun present_action_tap_emits_open_event_with_actionId_without_ack() {
    var opened: RemoteMessageEvent? = null
    ComRaid.addNotificationOpenedListener { opened = it }
    ComRaid.presentLocalNotification(
      ComRaidNotification(
        id = "quiz",
        title = "Ready",
        body = "Start the quiz",
        data = mapOf("screen" to "quiz"),
        actions = listOf(ComRaidNotificationAction("START_QUIZ", "Start Quiz"))
      )
    )

    tap(shown().single().actions.single().actionIntent)

    assertEquals("START_QUIZ", opened?.actionId)
    assertEquals("Ready", opened?.title)
    assertEquals("Start the quiz", opened?.body)
    assertEquals("quiz", opened?.data?.get("screen"))
    assertNull(opened?.deliveryId)
    assertNull(opened?.attributionToken)
    assertTrue(transport.requests.none { it.path.contains("/opened") })
  }

  @Test
  fun present_tap_with_no_listeners_is_available_from_getInitialNotification() {
    ComRaid.presentLocalNotification(
      ComRaidNotification(id = "quiz", title = "Ready", body = "Start the quiz", data = mapOf("screen" to "quiz"))
    )

    tap(shown().single().contentIntent)

    val initial = ComRaid.getInitialNotification()
    assertEquals("Ready", initial?.title)
    assertEquals("Start the quiz", initial?.body)
    assertEquals("quiz", initial?.data?.get("screen"))
    assertNull(initial?.deliveryId)
    assertNull(ComRaid.getInitialNotification())
  }

  @Test
  fun scheduled_local_notification_keeps_actions_and_sound_on_the_alarm() {
    ComRaid.resetForTests()
    transport = RecordingTransport()
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = android.R.drawable.sym_def_app_icon),
      transport = transport,
      tokenProvider = object : TokenProvider {
        override fun currentToken() = "token"
      },
      subscriptionStore = InMemorySubscriptionStore(),
      scheduleStore = ScheduleStore(app),
      timerStore = TimerStore(app),
      scheduler = ComraidScheduler(app),
      context = app
    )
    val notification = ComRaidNotification(
      id = "quiz",
      title = "Ready",
      body = "Start the quiz",
      channelId = "comraid.general",
      actions = listOf(ComRaidNotificationAction("START_QUIZ", "Start Quiz")),
      sound = "chime"
    )
    ComRaid.schedule(
      ComRaidScheduleRequest(notification = notification, triggerAtMillis = System.currentTimeMillis() + 60_000L)
    )

    val alarm = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single()
    val extras = shadowOf(alarm.operation).savedIntent
    assertEquals("quiz", extras.getStringExtra(ComraidScheduler.EXTRA_ID))
    assertEquals("chime", extras.getStringExtra(ComraidScheduler.EXTRA_SOUND))
    assertTrue(extras.getStringExtra(ComraidScheduler.EXTRA_ACTIONS)!!.contains("START_QUIZ"))
  }

  @Test
  fun scheduled_fire_posts_actions_and_action_tap_emits_open_event() {
    ComRaid.resetForTests()
    transport = RecordingTransport()
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = android.R.drawable.sym_def_app_icon),
      transport = transport,
      tokenProvider = object : TokenProvider {
        override fun currentToken() = "token"
      },
      subscriptionStore = InMemorySubscriptionStore(),
      scheduleStore = ScheduleStore(app),
      timerStore = TimerStore(app),
      scheduler = ComraidScheduler(app),
      context = app
    )
    var opened: RemoteMessageEvent? = null
    ComRaid.addNotificationOpenedListener { opened = it }
    val notification = ComRaidNotification(
      id = "quiz",
      title = "Ready",
      body = "Start the quiz",
      data = mapOf("screen" to "quiz"),
      actions = listOf(ComRaidNotificationAction("START_QUIZ", "Start Quiz")),
      sound = "chime"
    )
    ComRaid.schedule(
      ComRaidScheduleRequest(notification = notification, triggerAtMillis = System.currentTimeMillis() + 60_000L)
    )
    val alarm = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single()
    ComraidAlarmReceiver().onReceive(app, shadowOf(alarm.operation).savedIntent)

    val posted = shown().single()
    assertEquals(1, posted.actions.size)
    tap(posted.actions.single().actionIntent)
    assertEquals("START_QUIZ", opened?.actionId)
    assertEquals("Ready", opened?.title)
    assertNull(opened?.deliveryId)
    assertTrue(transport.requests.none { it.path.contains("/opened") })
  }

  @Test
  @Config(sdk = [25])
  fun presentLocalNotification_applies_specified_sound_below_android_8() {
    ComRaid.presentLocalNotification(
      ComRaidNotification(id = "local-now", title = "Hello", body = "World", sound = "chime")
    )

    val notification = shown().single()
    assertEquals(rawSoundUri("chime"), notification.sound)
  }

  @Test
  @Config(sdk = [25])
  fun presentLocalNotification_omitted_sound_uses_sdk_default_below_android_8() {
    configure(defaultChannelSound = "chime")
    ComRaid.presentLocalNotification(
      ComRaidNotification(id = "local-now", title = "Hello", body = "World")
    )

    assertEquals(rawSoundUri("chime"), shown().single().sound)
  }

  @Test
  fun presentLocalNotification_on_android_8_posts_on_the_channel() {
    ComRaid.presentLocalNotification(
      ComRaidNotification(id = "local-now", title = "Hello", body = "World", sound = "chime")
    )

    val notification = shown().single()
    assertEquals("comraid.general", notification.channelId)
    assertEquals("Hello", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    // API 26+ plays the channel sound; the posted notification must not carry a per-notification raw URI.
    assertNotEquals(rawSoundUri("chime"), notification.sound)
  }

  /** Host `res/raw` URI the SDK applies with [android.app.Notification.Builder.setSound] below Android 8. */
  private fun rawSoundUri(name: String): Uri {
    val resId = app.resources.getIdentifier(name, "raw", app.packageName)
    assertTrue("test host must ship res/raw/$name", resId != 0)
    return Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${app.packageName}/$resId")
  }

  private fun tap(pending: PendingIntent) {
    val intent = shadowOf(pending).savedIntent
    assertEquals(ComraidLocalOpenActivity::class.java.name, intent.component?.className)
    Robolectric.buildActivity(ComraidLocalOpenActivity::class.java, intent).create()
  }

  private class RecordingTransport : HttpTransport {
    val requests: MutableList<HttpRequest> = java.util.Collections.synchronizedList(mutableListOf())

    override fun execute(request: HttpRequest): HttpResponse {
      requests.add(request)
      return HttpResponse(200, "{}")
    }
  }
}
