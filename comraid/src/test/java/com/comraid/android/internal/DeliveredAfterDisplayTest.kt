package com.comraid.android.internal

import android.app.NotificationChannel
import android.app.NotificationManager
import com.comraid.android.ComRaid
import com.comraid.android.ComRaidConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * "Delivered" means a person could see it: the SDK draws the notification first and reports delivered
 * afterwards, and not at all for a push it was not able to draw. A push that is deliberately not
 * drawn here (a Data-only push, a countdown that already ended) is still reported: the device has it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DeliveredAfterDisplayTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val manager get() = app.getSystemService(NotificationManager::class.java)
  private lateinit var transport: RecordingTransport
  private lateinit var helpers: BackgroundAckHelpers

  @Before
  fun setUp() {
    ComRaid.resetForTests()
    transport = RecordingTransport()
    val configuration = ComRaidConfiguration(
      appId = "cr_app_test",
      apiBaseUrl = "https://api.example.com",
      smallIconResourceId = android.R.drawable.sym_def_app_icon
    )
    helpers = BackgroundAckHelpers(
      queue = AckQueue(
        apiBaseUrl = configuration.apiBaseUrl,
        store = InMemoryAckQueueStore(),
        transport = transport,
        flushScheduler = NoopFlushScheduler()
      ),
      configuration = configuration
    )
  }

  private fun push(vararg extra: Pair<String, String>) = mapOf(
    "cr_delivery_id" to "d-1",
    "cr_attribution_token" to "tok-1",
    "cr_title" to "Hello",
    "cr_body" to "World",
    *extra
  )

  private fun receive(data: Map<String, String>) = RemoteMessageReceive.handle(
    context = app,
    helpers = helpers,
    data = data,
    hasFcmNotificationBlock = false,
    appInForeground = false
  )

  private fun deliveredRequests(): List<HttpRequest> {
    // The report is saved at once and sent by a background flush: give that a moment.
    Thread.sleep(300)
    return transport.requests.filter { it.path == "/deliveries/d-1/delivered" }
  }

  @Test
  fun a_push_that_is_drawn_is_reported_delivered() {
    receive(push())

    assertEquals(1, shadowOf(manager).allNotifications.size)
    assertEquals(1, transport.awaitRequests(1).count { it.path == "/deliveries/d-1/delivered" })
  }

  @Test
  fun a_push_is_not_reported_delivered_when_notifications_are_off_for_the_app() {
    shadowOf(manager).setNotificationsEnabled(false)

    receive(push())

    assertTrue(shadowOf(manager).allNotifications.isEmpty())
    assertTrue(deliveredRequests().isEmpty())
  }

  @Test
  fun a_push_is_not_reported_delivered_when_its_channel_is_switched_off() {
    manager.createNotificationChannel(NotificationChannel("muted", "Muted", NotificationManager.IMPORTANCE_NONE))

    receive(push("cr_android_channel_id" to "muted"))

    assertTrue(shadowOf(manager).allNotifications.isEmpty())
    assertTrue(deliveredRequests().isEmpty())
  }

  @Test
  fun a_countdown_that_already_ended_is_not_drawn_but_is_reported_delivered() {
    receive(push("cr_countdown_ends_at" to "${System.currentTimeMillis() - 1_000}"))

    assertTrue(shadowOf(manager).allNotifications.isEmpty())
    assertEquals(1, transport.awaitRequests(1).count { it.path == "/deliveries/d-1/delivered" })
  }

  @Test
  fun a_data_only_push_is_reported_delivered_without_being_drawn() {
    receive(push("cr_data_only" to "true"))

    assertTrue(shadowOf(manager).allNotifications.isEmpty())
    assertEquals(1, transport.awaitRequests(1).count { it.path == "/deliveries/d-1/delivered" })
  }

  private class InMemoryAckQueueStore : AckQueueStore {
    private val map = mutableMapOf<String, String>()

    override fun get(key: String): String? = map[key]

    override fun set(key: String, value: String) {
      map[key] = value
    }
  }

  private class RecordingTransport : HttpTransport {
    val requests: MutableList<HttpRequest> = java.util.Collections.synchronizedList(mutableListOf())

    fun awaitRequests(count: Int, timeoutMs: Long = 5_000): List<HttpRequest> {
      val deadline = System.currentTimeMillis() + timeoutMs
      while (requests.size < count && System.currentTimeMillis() < deadline) Thread.sleep(10)
      return requests.toList()
    }

    override fun execute(request: HttpRequest): HttpResponse {
      requests.add(request)
      return HttpResponse(200, """{"delivery_id":"d-1","status":"delivered"}""")
    }
  }

  private class NoopFlushScheduler : AckFlushScheduler {
    override fun schedule() = Unit
  }
}
