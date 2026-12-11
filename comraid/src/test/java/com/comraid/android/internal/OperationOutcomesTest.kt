package com.comraid.android.internal

import com.comraid.android.internal.diagnostics.FakeReporter
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.InAppLayout
import com.comraid.android.models.InAppMessage
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Seam: every component reports its FINAL outcome to the reporter exactly once. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class OperationOutcomesTest {
  private val reporter = FakeReporter()
  private var now = 1_000_000L
  private val store = object : AckQueueStore {
    val map = mutableMapOf<String, String>()
    override fun get(key: String) = map[key]
    override fun set(key: String, value: String) {
      map[key] = value
    }
  }
  private var response: () -> HttpResponse = { HttpResponse(200, "{}") }
  private var failure: Throwable? = null
  private val transport = HttpTransport {
    failure?.let { throw it }
    response()
  }

  private fun queue(maxSize: Int = 100, maxAgeMs: Long = 1000L * 60 * 60) = AckQueue(
    apiBaseUrl = "https://api.example.com",
    store = store,
    transport = transport,
    clock = { now },
    maxSize = maxSize,
    maxAgeMs = maxAgeMs,
    reporter = reporter
  )

  private fun payload(id: String) = mapOf("cr_delivery_id" to id, "cr_attribution_token" to "tok-$id")

  @Before fun setUp() {
    now = 1_000_000L
  }

  // ---- ack_send

  @Test fun ack_success_is_one_success() {
    val q = queue()
    q.enqueueFromPayload(AckKind.DELIVERED, payload("d1"))
    q.flush()
    assertEquals(listOf("ack_send:ok"), reporter.summary(Operations.ACK_SEND))
  }

  @Test fun ack_final_4xx_is_one_failure_with_status_and_class() {
    response = { HttpResponse(404, """{"error":{"code":"not_found","message":"secret detail"}}""") }
    val q = queue()
    q.enqueueFromPayload(AckKind.DELIVERED, payload("d1"))
    q.flush()
    q.flush()
    assertEquals(listOf("ack_send:http_client/404"), reporter.summary(Operations.ACK_SEND))
  }

  @Test fun ack_retried_then_succeeded_is_one_success_and_no_failure() {
    val q = queue()
    q.enqueueFromPayload(AckKind.DELIVERED, payload("d1"))
    response = { HttpResponse(503, "") }
    q.flush()
    assertTrue("a retryable failure that stays queued is not an outcome", reporter.events.isEmpty())
    now += 10 * 60_000L
    failure = IOException("offline")
    q.flush()
    assertTrue(reporter.events.isEmpty())
    now += 10 * 60_000L
    failure = null
    response = { HttpResponse(200, "{}") }
    q.flush()
    assertEquals(listOf("ack_send:ok"), reporter.summary(Operations.ACK_SEND))
  }

  @Test fun ack_expiring_after_retries_is_one_classified_failure() {
    val q = queue(maxAgeMs = 60_000L)
    q.enqueueFromPayload(AckKind.DELIVERED, payload("d1"))
    response = { HttpResponse(503, "") }
    q.flush()
    assertTrue(reporter.events.isEmpty())
    now += 120_000L
    q.flush()
    q.flush()
    assertEquals(listOf("ack_send:http_server/503"), reporter.summary(Operations.ACK_SEND))
  }

  @Test fun ack_dropped_for_capacity_is_a_failure() {
    val q = queue(maxSize = 1)
    q.enqueueFromPayload(AckKind.DELIVERED, payload("d1"))
    q.enqueueFromPayload(AckKind.DELIVERED, payload("d2"))
    assertEquals(listOf("ack_send:storage"), reporter.summary(Operations.ACK_SEND))
  }

  @Test fun ack_queue_payload_never_reaches_reporter() {
    response = { HttpResponse(400, "") }
    val q = queue()
    q.enqueueFromPayload(AckKind.DELIVERED, payload("secret-delivery"))
    q.flush()
    assertFalse(reporter.events.toString().contains("secret"))
    assertFalse(reporter.events.toString().contains("tok-"))
  }

  @Test fun corrupt_ack_queue_is_a_single_storage_recovery_failure() {
    val q = queue()
    store.map[q.storageKey()] = "{not json"
    q.hasPending()
    q.enqueueFromPayload(AckKind.DELIVERED, payload("d1"))
    assertEquals(listOf("storage_recovery:parse"), reporter.summary(Operations.STORAGE_RECOVERY))
  }

  // ---- token_refresh

  @Test fun token_refresh_success_first_try_is_one_success() {
    val state = TokenRefreshState(RuntimeEnvironment.getApplication())
    TokenRefreshRetry.attempt(state, refresh = {}, scheduleRetry = {}, reporter = reporter)
    assertEquals(listOf("token_refresh:ok"), reporter.summary(Operations.TOKEN_REFRESH))
  }

  @Test fun token_refresh_failure_with_retry_scheduled_is_not_final_then_success_counts_once() {
    val state = TokenRefreshState(RuntimeEnvironment.getApplication())
    var scheduled = 0
    TokenRefreshRetry.attempt(state, refresh = { throw IOException("offline") }, scheduleRetry = { scheduled++ }, reporter = reporter)
    assertEquals(1, scheduled)
    assertTrue(reporter.events.isEmpty())
    TokenRefreshRetry.attempt(state, refresh = {}, scheduleRetry = { scheduled++ }, reporter = reporter)
    assertEquals(listOf("token_refresh:ok"), reporter.summary(Operations.TOKEN_REFRESH))
  }

  @Test fun token_refresh_failure_without_any_retry_is_final() {
    val state = TokenRefreshState(RuntimeEnvironment.getApplication())
    TokenRefreshRetry.attempt(
      state,
      refresh = { throw com.comraid.android.models.ComRaidException.ApiError("x", 503, "http_server") },
      scheduleRetry = { error("no work manager") },
      reporter = reporter
    )
    assertEquals(listOf("token_refresh:http_server/503"), reporter.summary(Operations.TOKEN_REFRESH))
  }

  // ---- in_app_fetch

  private fun inApp(fetcher: () -> List<FetchedInAppMessage>, blob: JsonBlobStore = InMemoryJsonBlobStore()) = InAppMessageManager(
    fetcher = fetcher,
    acks = object : InAppAckSink {
      override fun delivered(deliveryId: String, token: String) = Unit
      override fun opened(deliveryId: String, token: String, actionId: String?) = Unit
      override fun dismissed(deliveryId: String, token: String) = Unit
    },
    store = blob,
    clock = { now },
    runInBackground = { it() },
    runOnMain = { it() },
    display = object : InAppDisplay {
      override fun isAvailable() = false
      override fun show(message: InAppMessage, handle: com.comraid.android.listeners.InAppMessageHandle) = false
    },
    reporter = reporter
  )

  @Test fun in_app_fetch_success_and_failure_each_report_once() {
    var fail = false
    val manager = inApp({ if (fail) throw com.comraid.android.models.ComRaidException.ApiError("x", 500, "http_server") else emptyList() })
    manager.onForeground()
    fail = true
    manager.onForeground()
    assertEquals(listOf("in_app_fetch:ok", "in_app_fetch:http_server/500"), reporter.summary(Operations.IN_APP_FETCH))
  }

  @Test fun in_app_fetch_without_subscription_is_not_an_outcome() {
    inApp({ throw NoRegisteredSubscription() }).onForeground()
    assertTrue(reporter.events.isEmpty())
  }

  @Test fun corrupt_in_app_cache_is_a_storage_recovery_failure() {
    val blob = InMemoryJsonBlobStore().also { it.write("{broken") }
    inApp({ emptyList() }, blob)
    assertEquals(listOf("storage_recovery:parse"), reporter.summary(Operations.STORAGE_RECOVERY))
  }

  // ---- storage_recovery (schedule / timer / shown blobs)

  @Test fun corrupt_schedule_blob_reports_once_per_distinct_corruption() {
    val blob = InMemoryJsonBlobStore().also { it.write("[{oops") }
    val schedules = ScheduleStore(blob, reporter)
    schedules.all()
    schedules.all()
    assertEquals(listOf("storage_recovery:parse"), reporter.summary(Operations.STORAGE_RECOVERY))
    // A healthy store reports nothing.
    ScheduleStore(InMemoryJsonBlobStore(), reporter).put(
      ComRaidScheduleRequest(ComRaidNotification(id = "a", title = "t", body = "b"), triggerAtMillis = 5)
    )
    assertEquals(1, reporter.events.size)
  }

  @Test fun corrupt_timer_and_shown_blobs_report_failures() {
    TimerStore(InMemoryJsonBlobStore().also { it.write("nope") }, reporter).all()
    ShownStore(InMemoryJsonBlobStore().also { it.write("nope") }, reporter).all()
    assertEquals(2, reporter.of(Operations.STORAGE_RECOVERY).size)
  }
}
