package com.comraid.android

import android.app.NotificationManager
import android.content.Context
import com.comraid.android.internal.AckFlushScheduler
import com.comraid.android.internal.AckQueue
import com.comraid.android.internal.AckQueueStore
import com.comraid.android.internal.BackgroundAckHelpers
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.RemoteMessageReceive
import com.comraid.android.internal.SdkConfigStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.listeners.RemoteMessageListener
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a push shows while the app is open, by `displayForegroundNotifications` and foreground handler. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ForegroundHandlerDisplayTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val manager = context.getSystemService(NotificationManager::class.java)
  private val acks = MemoryStore()
  private lateinit var queue: AckQueue
  private var handled = 0
  private val ignore = RemoteMessageListener { handled++ }

  @Before
  fun setUp() = ComRaid.resetForTests()

  @After
  fun tearDown() = ComRaid.resetForTests()

  @Test
  fun without_a_handler_it_shows_unless_the_setting_is_false() {
    assertEquals(1, shownAfterPush(setting = null))
    assertEquals(1, shownAfterPush(setting = true))
    assertEquals(0, shownAfterPush(setting = false))
  }

  @Test
  fun with_a_handler_it_shows_only_when_the_setting_is_true() {
    ComRaid.addForegroundMessageListener(ignore)
    assertEquals(0, shownAfterPush(setting = null))
    assertEquals(1, shownAfterPush(setting = true))
    assertEquals(0, shownAfterPush(setting = false))
    assertEquals(3, handled)
  }

  @Test
  fun a_handler_that_ignores_or_throws_shows_nothing_and_is_delivered_once() {
    ComRaid.addForegroundMessageListener(ignore)
    assertEquals(0, shownAfterPush(setting = null))
    assertEquals(listOf("delivered"), queuedAcks())

    ComRaid.removeForegroundMessageListener(ignore)
    ComRaid.addForegroundMessageListener { error("handler failed") }
    assertEquals(0, shownAfterPush(setting = null))
    assertEquals(listOf("delivered"), queuedAcks())
  }

  @Test
  fun presentNotification_shows_one_whatever_the_setting_is_and_however_often_it_is_called() {
    ComRaid.addForegroundMessageListener {
      handled++
      present(it)
      present(it)
    }
    listOf(null, true, false).forEach { setting ->
      assertEquals("setting $setting", 1, shownAfterPush(setting))
    }
    assertEquals(3, handled)
  }

  @Test
  fun data_only_never_shows_by_itself_but_can_be_presented() {
    val dataOnly = push + ("cr_data_only" to "true")
    assertEquals(0, shownAfterPush(setting = true, data = dataOnly))

    ComRaid.addForegroundMessageListener(ignore)
    assertEquals(0, shownAfterPush(setting = true, data = dataOnly))
    assertEquals(1, handled)

    ComRaid.addForegroundMessageListener { present(it) }
    assertEquals(1, shownAfterPush(setting = null, data = dataOnly))
  }

  @Test
  fun removing_the_last_handler_brings_automatic_display_back() {
    val other = RemoteMessageListener { handled++ }
    ComRaid.addForegroundMessageListener(ignore)
    ComRaid.addForegroundMessageListener(other)
    ComRaid.removeForegroundMessageListener(other)
    assertEquals(0, shownAfterPush(setting = null))
    ComRaid.removeForegroundMessageListener(ignore)
    assertEquals(1, shownAfterPush(setting = null))
  }

  @Test
  fun a_handler_that_removes_itself_still_decides_for_that_push() {
    lateinit var once: RemoteMessageListener
    once = RemoteMessageListener { ComRaid.removeForegroundMessageListener(once) }
    ComRaid.addForegroundMessageListener(once)
    assertEquals(0, shownAfterPush(setting = null))
    assertEquals(1, shownAfterPush(setting = null))
  }

  @Test
  fun a_wrapper_listener_gets_events_without_counting_as_a_handler() {
    ComRaid.addForegroundMessageListener(ignore, isHandler = false)
    assertEquals(1, shownAfterPush(setting = null))
    ComRaid.addForegroundMessageListener(ignore, isHandler = true)
    assertEquals(0, shownAfterPush(setting = null))
    ComRaid.addForegroundMessageListener(ignore, isHandler = false)
    assertEquals(1, shownAfterPush(setting = null))
    assertEquals("attached once, whatever its role", 3, handled)
  }

  @Test
  fun a_push_that_arrives_while_the_app_is_not_open_ignores_the_handler_and_the_setting() {
    ComRaid.addForegroundMessageListener(ignore)
    assertEquals(1, shownAfterPush(setting = null, appInForeground = false))
    assertEquals(1, shownAfterPush(setting = false, appInForeground = false))
    assertEquals(0, handled)
  }

  @Test
  fun the_saved_setting_keeps_not_set_apart_from_true_and_false() {
    val store = SdkConfigStore(context)
    listOf(true, null, false, null).forEach { setting ->
      store.save(configuration(setting))
      assertEquals(setting, store.load()!!.displayForegroundNotifications)
    }
    assertNull(ComRaidConfiguration.Builder("cr_app_test", 7).build().toBuilder().build().displayForegroundNotifications)
  }

  private val push = mapOf(
    "cr_delivery_id" to "d-1",
    "cr_attribution_token" to "tok-1",
    "cr_title" to "Hello",
    "cr_body" to "World"
  )

  /** Present and wait: on the main thread the SDK draws from a background thread. */
  private fun present(event: RemoteMessageEvent) {
    ComRaid.presentNotification(event)
    val deadline = System.currentTimeMillis() + 5_000
    while (manager.activeNotifications.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5)
  }

  private fun shownAfterPush(setting: Boolean?, data: Map<String, String> = push, appInForeground: Boolean = true): Int {
    manager.cancelAll()
    acks.values.clear()
    val configuration = configuration(setting)
    SdkConfigStore(context).save(configuration)
    ComRaid.configureForTests(
      configuration = configuration,
      transport = HttpTransport { HttpResponse(503, "") },
      tokenProvider = TokenProvider { "token" },
      subscriptionStore = InMemorySubscriptionStore(),
      context = context
    )
    queue = AckQueue(
      apiBaseUrl = configuration.apiBaseUrl,
      store = acks,
      // Refused sends stay queued, so the test can count them.
      transport = HttpTransport { HttpResponse(503, "") },
      flushScheduler = object : AckFlushScheduler {
        override fun schedule() = Unit
      }
    )
    RemoteMessageReceive.handle(context, BackgroundAckHelpers(queue, configuration), data, false, appInForeground)
    return manager.activeNotifications.size
  }

  private fun queuedAcks(): List<String> {
    val stored = JSONArray(acks.values.getValue(queue.storageKey()))
    return (0 until stored.length()).map { stored.getJSONObject(it).getString("kind") }
  }

  private fun configuration(setting: Boolean?) = ComRaidConfiguration(
    appId = "cr_app_test",
    apiBaseUrl = "https://api.example.com",
    smallIconResourceId = android.R.drawable.sym_def_app_icon,
    displayForegroundNotifications = setting
  )

  private class MemoryStore : AckQueueStore {
    val values = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun get(key: String): String? = values[key]
    override fun set(key: String, value: String) {
      values[key] = value
    }
  }
}
