package com.comraid.android

import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.models.ComRaidException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The server detached this device, so it refuses the stored Subscription: the SDK registers a fresh one. */
class ComRaidDetachRecoveryTest {
  private lateinit var server: FakeServer
  private lateinit var store: InMemorySubscriptionStore

  private val goneAnswers = listOf(
    error(401, "unauthorized"),
    error(404, "not_found"),
    error(409, "subscription_inactive")
  )

  @Before
  fun setUp() = start()

  private fun start() {
    ComRaid.resetForTests()
    server = FakeServer()
    store = InMemorySubscriptionStore()
    store.save("sub-old", "cred-old")
    store.setExternalUserId("asha")
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = 1),
      transport = server,
      tokenProvider = object : TokenProvider {
        override fun currentToken(): String = "fcm-token-1"
      },
      subscriptionStore = store
    )
  }

  @Test
  fun login_registers_a_fresh_subscription_and_tries_once_more() {
    for (gone in goneAnswers) {
      start()
      server.onOld = gone

      ComRaid.login("ravi", jwt = "jwt-ravi")

      assertEquals(
        listOf("/mobile/subscriptions/sub-old/login", "/mobile/subscriptions", "/mobile/subscriptions/sub-1/login"),
        server.paths()
      )
      val retry = JSONObject(server.requests.last().body!!)
      assertEquals("ravi", retry.getString("external_user_id"))
      assertEquals("jwt-ravi", retry.getString("jwt"))
      assertEquals("cred-1", retry.getString("subscription_credential"))
      assertEquals("sub-1", store.subscriptionId)
      assertEquals("cred-1", store.credential)
      assertEquals("ravi", store.externalUserId)
    }
  }

  @Test
  fun login_gives_up_after_one_recovery() {
    server.onOld = error(401, "unauthorized")
    server.onFresh = error(401, "unauthorized")

    assertThrows(ComRaidException.ApiError::class.java) { ComRaid.login("ravi") }

    assertEquals(3, server.requests.size)
    assertNull(store.externalUserId)
  }

  @Test
  fun login_passes_other_refusals_on() {
    val others = listOf(
      error(401, "jwt_required"),
      error(401, "jwt_invalid"),
      error(401, "jwt_expired"),
      error(401, "jwt_mismatch"),
      error(403, "identity_key_required"),
      error(500, "internal_error"),
      HttpResponse(404, "<html>Not found</html>")
    )
    for (other in others) {
      start()
      server.onOld = other

      assertThrows(ComRaidException.ApiError::class.java) { ComRaid.login("ravi") }

      assertEquals(listOf("/mobile/subscriptions/sub-old/login"), server.paths())
      assertOldStateKept()
    }
  }

  @Test
  fun a_wrong_app_id_changes_nothing() {
    server.onOld = error(401, "unauthorized")
    server.onRegister = error(401, "unauthorized", "Invalid App ID")

    for (call in listOf({ ComRaid.login("ravi") }, { ComRaid.logout() })) {
      val thrown = assertThrows(ComRaidException.ApiError::class.java) { call() }
      assertEquals("Invalid App ID", thrown.message)
      assertOldStateKept()
    }
  }

  @Test
  fun logout_counts_as_logged_out() {
    for (gone in goneAnswers) {
      start()
      server.onOld = gone

      ComRaid.logout()

      assertEquals(listOf("/mobile/subscriptions/sub-old/logout", "/mobile/subscriptions"), server.paths())
      assertFreshAndAnonymous()
    }
  }

  @Test
  fun foreground_replaces_the_subscription_without_logging_the_user_back_in() {
    for (gone in goneAnswers) {
      start()
      server.onOld = gone

      ComRaid.handleAppForegroundForTests()

      waitUntil { store.subscriptionId == "sub-1" }
      assertFreshAndAnonymous()
      assertTrue(server.paths().none { it.endsWith("/login") })
      assertThrows(ComRaidException.NotReady::class.java) { ComRaid.setAttributes(mapOf("plan" to "pro")) }
    }
  }

  @Test
  fun register_after_a_detach_forgets_the_old_user() {
    ComRaid.registerBlocking()

    assertFreshAndAnonymous()
  }

  @Test
  fun register_of_the_same_subscription_keeps_the_user() {
    server.onRegister = HttpResponse(200, """{"subscription_id":"sub-old","anonymous":false}""")

    ComRaid.registerBlocking()

    assertOldStateKept()
  }

  @Test
  fun calls_that_fail_together_register_once() {
    val bothRefused = CountDownLatch(2)
    server.onOld = error(401, "unauthorized")
    server.beforeOldAnswer = {
      bothRefused.countDown()
      bothRefused.await(5, TimeUnit.SECONDS)
    }

    val failures = mutableListOf<Throwable>()
    val calls = listOf("ravi", "ravi").map { user ->
      thread { runCatching { ComRaid.login(user) }.onFailure { synchronized(failures) { failures += it } } }
    }
    calls.forEach { it.join(10_000) }

    assertEquals(emptyList<Throwable>(), failures)
    assertEquals(1, server.paths().count { it == "/mobile/subscriptions" })
    assertEquals("sub-1", store.subscriptionId)
    assertEquals("ravi", store.externalUserId)
  }

  private fun assertOldStateKept() {
    assertEquals("sub-old", store.subscriptionId)
    assertEquals("cred-old", store.credential)
    assertEquals("asha", store.externalUserId)
  }

  private fun assertFreshAndAnonymous() {
    assertEquals("sub-1", store.subscriptionId)
    assertEquals("cred-1", store.credential)
    assertNull(store.externalUserId)
    assertFalse(server.paths().any { it.startsWith("/mobile/subscriptions/sub-1/login") })
  }

  private fun waitUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 5_000
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) throw AssertionError("timed out; requests: ${server.paths()}")
      Thread.sleep(5)
    }
  }

  private fun error(status: Int, code: String, message: String = code) =
    HttpResponse(status, """{"error":{"code":"$code","message":"$message"}}""")

  /** Answers by path: the detached Subscription, a register, or the fresh Subscription. */
  private class FakeServer : HttpTransport {
    val requests = mutableListOf<HttpRequest>()
    var onOld = HttpResponse(200, "{}")
    var onFresh = HttpResponse(200, "{}")
    var onRegister: HttpResponse? = null
    var beforeOldAnswer: () -> Unit = {}
    private var registered = 0

    fun paths(): List<String> = synchronized(requests) { requests.map { it.path }.filterNot { it.endsWith("/in-app-messages") } }

    override fun execute(request: HttpRequest): HttpResponse {
      synchronized(requests) { requests += request }
      if (request.path.endsWith("/in-app-messages")) return HttpResponse(200, """{"messages":[]}""")
      if (request.path == "/mobile/subscriptions") {
        return onRegister ?: synchronized(this) {
          registered++
          HttpResponse(201, """{"subscription_id":"sub-$registered","subscription_credential":"cred-$registered","anonymous":true}""")
        }
      }
      if (request.path.contains("/sub-old/")) {
        beforeOldAnswer()
        return onOld
      }
      return onFresh
    }
  }
}
