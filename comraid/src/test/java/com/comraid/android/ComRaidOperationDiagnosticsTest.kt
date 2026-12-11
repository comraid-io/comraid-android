package com.comraid.android

import com.comraid.android.internal.DeviceInfoProvider
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemoryJsonBlobStore
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.NotificationScheduler
import com.comraid.android.internal.ScheduleStore
import com.comraid.android.internal.TimerStore
import com.comraid.android.internal.TokenProvider
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.FakeReporter
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.models.ComRaidException
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.ComRaidScheduleResult
import com.comraid.android.models.DeviceProperties
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Seam: public entry points report their final outcome (register, session, local_restore) once. */
class ComRaidOperationDiagnosticsTest {
  private val reporter = FakeReporter()
  private val store = InMemorySubscriptionStore()
  private var nowMs = 1_000_000L
  private var respond: () -> HttpResponse = { HttpResponse(201, REGISTERED) }
  private val requests = mutableListOf<HttpRequest>()
  private var token = "fcm-token-SECRET"
  private var tokenFails: Throwable? = null
  private val scheduler = object : NotificationScheduler {
    var fail = false
    override fun schedule(request: ComRaidScheduleRequest, configuration: ComRaidConfiguration): ComRaidScheduleResult {
      if (fail) throw SecurityException("alarm denied with secret")
      return ComRaidScheduleResult(request.notification.id, request.precision, request.precision, request.triggerAtMillis)
    }
    override fun cancel(id: String) = Unit
  }
  private lateinit var scheduleStore: ScheduleStore

  @Before fun setUp() {
    Diag.override = reporter
    ComRaid.resetForTests()
    scheduleStore = ScheduleStore(InMemoryJsonBlobStore())
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = 1),
      transport = { request ->
        requests += request
        respond()
      },
      tokenProvider = TokenProvider {
        tokenFails?.let { throw it }
        token
      },
      subscriptionStore = store,
      scheduleStore = scheduleStore,
      timerStore = TimerStore(InMemoryJsonBlobStore()),
      scheduler = scheduler,
      deviceInfoProvider = DeviceInfoProvider { DeviceProperties() },
      clock = { nowMs }
    )
  }

  @After fun tearDown() {
    Diag.override = null
    ComRaid.resetForTests()
  }

  @Test fun register_success_is_recorded_once() {
    ComRaid.registerBlocking()
    assertEquals(listOf("register:ok"), reporter.summary(Operations.REGISTER))
  }

  @Test fun register_http_failure_is_recorded_once_with_status_and_still_throws() {
    respond = { HttpResponse(503, """{"error":{"code":"unavailable","message":"secret message"}}""") }
    assertThrows(ComRaidException.ApiError::class.java) { ComRaid.registerBlocking() }
    assertEquals(listOf("register:http_server/503"), reporter.summary(Operations.REGISTER))
  }

  @Test fun register_rate_limited_and_auth_classes() {
    respond = { HttpResponse(429, "") }
    assertThrows(ComRaidException.ApiError::class.java) { ComRaid.registerBlocking() }
    respond = { HttpResponse(401, "") }
    assertThrows(ComRaidException.ApiError::class.java) { ComRaid.registerBlocking() }
    assertEquals(listOf("register:rate_limited/429", "register:auth/401"), reporter.summary(Operations.REGISTER))
  }

  @Test fun register_token_failure_and_transport_failure_are_classified_by_type() {
    tokenFails = ComRaidException.ApiError("Timed out", null, "timeout")
    assertThrows(ComRaidException.ApiError::class.java) { ComRaid.registerBlocking() }
    tokenFails = null
    val failing = IOException("secret-host")
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = 1),
      transport = { throw failing },
      tokenProvider = TokenProvider { token },
      subscriptionStore = store
    )
    assertThrows(IOException::class.java) { ComRaid.registerBlocking() }
    assertEquals(listOf("register:timeout", "register:network"), reporter.summary(Operations.REGISTER))
    assertFalse(reporter.events.toString().contains("secret"))
  }

  @Test fun register_retried_by_host_then_succeeded_counts_each_final_call_once() {
    respond = { HttpResponse(503, "") }
    assertThrows(ComRaidException.ApiError::class.java) { ComRaid.registerBlocking() }
    respond = { HttpResponse(201, REGISTERED) }
    ComRaid.registerBlocking()
    assertEquals(listOf("register:http_server/503", "register:ok"), reporter.summary(Operations.REGISTER))
  }

  @Test fun session_success_and_failure() {
    store.save("sub-1", "cred-1")
    respond = { HttpResponse(200, "{}") }
    ComRaid.handleAppForegroundForTests()
    assertEquals(listOf("session:ok"), reporter.summary(Operations.SESSION))

    nowMs += 3 * 60 * 60 * 1000L
    ComRaid.handleAppBackgroundForTests()
    nowMs += 3 * 60 * 60 * 1000L
    respond = { HttpResponse(500, "") }
    ComRaid.handleAppForegroundForTests()
    assertEquals(listOf("session:ok", "session:http_server/500"), reporter.summary(Operations.SESSION))
  }

  @Test fun session_not_attempted_without_subscription_records_nothing() {
    ComRaid.handleAppForegroundForTests()
    assertTrue(reporter.of(Operations.SESSION).isEmpty())
  }

  @Test fun local_restore_success() {
    ComRaid.schedule(ComRaidScheduleRequest(ComRaidNotification(id = "a", title = "t", body = "b"), triggerAtMillis = nowMs + 60_000))
    ComRaid.restoreForTests()
    assertEquals(listOf("local_restore:ok"), reporter.summary(Operations.LOCAL_RESTORE))
  }

  @Test fun local_restore_with_a_failing_alarm_is_one_failure_and_stays_swallowed() {
    ComRaid.schedule(ComRaidScheduleRequest(ComRaidNotification(id = "a", title = "t", body = "b"), triggerAtMillis = nowMs + 60_000))
    ComRaid.schedule(ComRaidScheduleRequest(ComRaidNotification(id = "b", title = "t", body = "b"), triggerAtMillis = nowMs + 90_000))
    scheduler.fail = true
    ComRaid.restoreForTests()
    assertEquals(listOf("local_restore:platform"), reporter.summary(Operations.LOCAL_RESTORE))
  }

  @Test fun local_restore_nothing_configured_records_nothing() {
    ComRaid.resetForTests()
    ComRaid.restoreForTests()
    assertTrue(reporter.events.isEmpty())
  }

  private companion object {
    const val REGISTERED =
      """{"subscription_id":"sub-new","subscription_credential":"cred-new","channel":"push","anonymous":true,"platform":"android","provider":"fcm"}"""
  }
}
