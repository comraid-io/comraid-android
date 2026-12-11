package com.comraid.android

import com.comraid.android.internal.ForegroundCounter
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.models.DeviceProperties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ComRaidLifecycleAndConcurrencyTest {
  private lateinit var store: InMemorySubscriptionStore
  private val requests = java.util.Collections.synchronizedList(mutableListOf<HttpRequest>())
  private val loginEntered = CountDownLatch(1)
  private val releaseLogin = CountDownLatch(1)

  @Before
  fun setUp() {
    ComRaid.resetForTests()
    store = InMemorySubscriptionStore()
    store.save("sub-1", "cred-1")
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = 1),
      transport = HttpTransport { request ->
        requests += request
        if (request.path.endsWith("/login")) {
          loginEntered.countDown()
          releaseLogin.await(5, TimeUnit.SECONDS)
          HttpResponse(200, """{"subscription_id":"sub-1","contact_id":"c","external_user_id":"u1","anonymous":false,"verified":false}""")
        } else if (request.path.endsWith("/attributes")) {
          HttpResponse(200, "{}")
        } else {
          HttpResponse(
            201,
            """{"subscription_id":"sub-1","subscription_credential":"cred-1","channel":"push","anonymous":false,"platform":"android","provider":"fcm"}"""
          )
        }
      },
      tokenProvider = TokenProvider { "token" },
      subscriptionStore = store
    )
  }

  @Test
  fun setDeviceProperties_during_login_is_not_reverted_and_login_is_kept() {
    val loginThread = Thread { ComRaid.login("u1") }
    loginThread.start()
    assertTrue(loginEntered.await(5, TimeUnit.SECONDS))

    ComRaid.setDeviceProperties(DeviceProperties(model = "Custom"))
    releaseLogin.countDown()
    loginThread.join(5_000)

    // externalUserId survived (setAttributes requires a logged-in Contact) ...
    ComRaid.setAttributes(mapOf("a" to "b"))
    // ... and deviceProperties survived login's write.
    ComRaid.registerBlocking()
    val register = synchronized(requests) { requests.last { it.path == "/mobile/subscriptions" } }
    assertEquals("Custom", JSONObject(register.body!!).getJSONObject("device").getString("model"))
  }

  @Test
  fun login_during_setDeviceProperties_style_interleave_keeps_both() {
    ComRaid.setDeviceProperties(DeviceProperties(model = "First"))
    releaseLogin.countDown()
    ComRaid.login("u1")
    ComRaid.setDeviceProperties(DeviceProperties(model = "Second"))
    ComRaid.setAttributes(mapOf("a" to "b"))
    ComRaid.registerBlocking()
    val register = synchronized(requests) { requests.last { it.path == "/mobile/subscriptions" } }
    assertEquals("Second", JSONObject(register.body!!).getJSONObject("device").getString("model"))
  }

  @Test
  fun foreground_counter_configure_after_first_activity_started() {
    var fg = 0
    var bg = 0
    val counter = ForegroundCounter({ fg++ }, { bg++ })

    // The first Activity was started before configure(): only its resume and stop are seen.
    counter.resumed()
    assertEquals(1, fg)
    counter.stopped()
    assertEquals(1, bg)
    counter.started()
    assertEquals(2, fg)
    counter.stopped()
    assertEquals(2, bg)
  }

  @Test
  fun foreground_counter_never_goes_negative() {
    var fg = 0
    var bg = 0
    val counter = ForegroundCounter({ fg++ }, { bg++ })

    counter.stopped() // stop of an Activity that was never counted
    assertEquals(0, bg)
    counter.started()
    assertEquals(1, fg)
    counter.resumed() // already foreground: no second event
    assertEquals(1, fg)
    counter.stopped()
    assertEquals(1, bg)
  }
}
