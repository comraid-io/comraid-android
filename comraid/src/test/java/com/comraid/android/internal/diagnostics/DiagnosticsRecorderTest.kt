@file:Suppress("ktlint:standard:no-wildcard-imports")

package com.comraid.android.internal.diagnostics

import com.comraid.android.ComRaidConsent
import com.comraid.android.ComRaidFailureEvent
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class DiagnosticsRecorderTest {
  private val events = mutableListOf<ComRaidFailureEvent>()

  @Before fun setUp() {
    DiagnosticsListeners.executor = DirectExecutor
    DiagnosticsListeners.clear()
  }

  @After fun tearDown() {
    DiagnosticsListeners.clear()
  }

  @Test fun counts_attempts_successes_failures_per_window() {
    val f = Fixture()
    repeat(3) { f.recorder.recordSuccess("register") }
    f.recorder.recordFailure("register", "network")
    f.now += 3_600_000L
    f.recorder.recordSuccess("register")
    val s = f.state()
    val c = s.counters.values.sortedBy { it.windowStart }
    assertEquals(2, c.size)
    assertEquals(4L, c[0].attempts)
    assertEquals(3L, c[0].successes)
    assertEquals(1L, c[0].failures)
    assertEquals(0L, c[0].windowStart % 3_600_000L)
    assertEquals(1L, c[1].attempts)
  }

  @Test fun failures_merge_by_operation_class_status_dims() {
    val f = Fixture()
    f.recorder.recordFailure("register", "http_server", 503)
    f.now += 1000
    f.recorder.recordFailure("register", "http_server", 503)
    f.recorder.recordFailure("register", "http_server", 502)
    f.recorder.recordFailure("session", "http_server", 503)
    val s = f.state()
    assertEquals(3, s.failures.size)
    val m = s.failures.values.first { it.operation == "register" && it.httpStatus == 503 }
    assertEquals(2L, m.count)
    assertEquals(m.firstSeen + 1000, m.lastSeen)
  }

  @Test fun different_dims_do_not_merge() {
    val f = Fixture()
    f.recorder.recordFailure("register", "network")
    val g = Fixture(kv = f.kv, dims = f.dims.copy(model = "Pixel 8"))
    g.recorder.recordFailure("register", "network")
    assertEquals(2, f.state().failures.size)
  }

  @Test fun track_success_failure_and_rethrows_original() {
    val f = Fixture()
    assertEquals(5, f.recorder.track("register") { 5 })
    val boom = SocketTimeoutException("secret-token-abc")
    try {
      f.recorder.track("session") { throw boom }
      fail()
    } catch (e: SocketTimeoutException) {
      assertSame(boom, e)
    }
    val s = f.state()
    assertEquals(1L, s.counters.values.first { it.operation == "register" }.successes)
    val fail = s.failures.values.single()
    assertEquals("timeout", fail.errorClass)
    assertFalse(f.kv.dump().contains("secret-token-abc"))
  }

  @Test fun classifier_by_type_only() {
    assertEquals("network", ErrorClassifier.classify(IOException("x")))
    assertEquals("parse", ErrorClassifier.classify(org.json.JSONException("x")))
    assertEquals("platform", ErrorClassifier.classify(SecurityException("x")))
    assertEquals("invalid_state", ErrorClassifier.classify(IllegalStateException("x")))
    assertEquals("unknown", ErrorClassifier.classify(RuntimeException("x")))
    assertEquals("rate_limited", ErrorClassifier.classifyHttp(429))
    assertEquals("auth", ErrorClassifier.classifyHttp(403))
    assertEquals("http_client", ErrorClassifier.classifyHttp(404))
    assertEquals("http_server", ErrorClassifier.classifyHttp(503))
  }

  @Test fun cancellation_is_not_a_failure() {
    val f = Fixture()
    try {
      f.recorder.track("register") { throw java.util.concurrent.CancellationException("c") }
    } catch (_: java.util.concurrent.CancellationException) {}
    assertTrue(f.state().failures.isEmpty())
  }

  @Test fun never_throws_when_storage_or_dims_break() {
    val kv = object : DiagnosticsKeyValueStore {
      override fun get(key: String): String? = throw IllegalStateException("boom")
      override fun set(key: String, value: String) = throw IllegalStateException("boom")
      override fun remove(key: String) = throw IllegalStateException("boom")
    }
    val r =
      DiagnosticsRecorder(DiagnosticsSettings(kv), DiagnosticsStorage(kv), { throw RuntimeException() }, "0.1.0", { 1L }, DirectExecutor)
    r.recordSuccess("register")
    r.recordFailure("register", "network")
    r.recordThrowable("x_y", RuntimeException())
    assertEquals(1, r.track("register") { 1 })
  }

  @Test fun invalid_operation_dropped_and_bad_class_becomes_unknown() {
    val f = Fixture()
    f.recorder.recordSuccess("Bad Op!")
    f.recorder.recordSuccess("eyJhbGciOi.secret")
    assertTrue(f.state().counters.isEmpty())
    f.recorder.recordFailure("register", "user@example.com", 99999)
    val e = f.state().failures.values.single()
    assertEquals("unknown", e.errorClass)
    assertNull(e.httpStatus)
  }

  @Test fun listener_gets_every_failure_even_when_not_granted_and_swallows_exceptions() {
    val f = Fixture()
    f.settings.setConsent(ComRaidConsent.NOT_GRANTED)
    DiagnosticsListeners.add { throw RuntimeException("listener bug") }
    DiagnosticsListeners.add { events += it }
    f.recorder.recordFailure("register", "http_server", 503)
    f.recorder.recordSuccess("register")
    assertEquals(1, events.size)
    assertEquals("register", events[0].operation)
    assertEquals("http_server", events[0].errorClass)
    assertEquals(503, events[0].httpStatus)
    assertEquals("0.1.0", events[0].sdkVersion)
    assertTrue(f.state().isEmpty())
  }

  @Test fun removed_listener_not_called() {
    val f = Fixture()
    val t = DiagnosticsListeners.add { events += it }
    DiagnosticsListeners.remove(t)
    f.recorder.recordFailure("register", "network")
    assertTrue(events.isEmpty())
  }

  @Test fun listener_dispatch_is_off_caller_path() {
    val f = Fixture()
    val queued = mutableListOf<Runnable>()
    DiagnosticsListeners.executor = java.util.concurrent.Executor { queued += it }
    DiagnosticsListeners.add { events += it }
    f.recorder.recordFailure("register", "network")
    assertTrue(events.isEmpty())
    assertEquals(1, queued.size)
    queued.forEach { it.run() }
    assertEquals(1, events.size)
  }

  // ---- consent ----

  @Test fun not_granted_collects_nothing_and_wipes_on_transition() {
    val f = Fixture()
    f.recorder.recordFailure("register", "network")
    f.uploader.flush() // seals + sends
    f.transport.response = { com.comraid.android.internal.HttpResponse(503, "") }
    f.recorder.recordFailure("register", "network")
    f.uploader.flush() // leaves a pending batch
    f.recorder.recordFailure("session", "network")
    assertTrue(f.storage.hasPending())
    assertFalse(f.state().isEmpty())
    f.recorder.onConsentChanged(ComRaidConsent.NOT_GRANTED)
    assertFalse(f.storage.hasPending())
    assertTrue(f.state().isEmpty())
    f.recorder.recordFailure("register", "network")
    f.recorder.recordSuccess("register")
    assertTrue(f.state().isEmpty())
    assertEquals(ComRaidConsent.NOT_GRANTED, f.recorder.consent())
  }

  @Test fun pending_collects_but_sends_nothing_then_granted_sends() {
    val f = Fixture()
    f.recorder.onConsentChanged(ComRaidConsent.PENDING)
    f.recorder.recordFailure("register", "network")
    assertEquals(FlushStatus.NOTHING_TO_SEND, f.uploader.flush())
    assertTrue(f.transport.requests.isEmpty())
    assertFalse(f.state().isEmpty())
    f.recorder.onConsentChanged(ComRaidConsent.GRANTED)
    assertTrue(f.scheduled.isNotEmpty())
    assertEquals(FlushStatus.DONE, f.uploader.flush())
    assertEquals(1, f.transport.requests.size)
  }

  @Test fun reporting_switch_off_wipes_and_blocks() {
    val f = Fixture()
    f.recorder.recordFailure("register", "network")
    f.recorder.onReportingEnabledChanged(false)
    assertTrue(f.state().isEmpty())
    assertFalse(f.recorder.reportingEnabled())
    f.recorder.recordFailure("register", "network")
    assertTrue(f.state().isEmpty())
    assertEquals(FlushStatus.NOTHING_TO_SEND, f.uploader.flush())
    f.recorder.onReportingEnabledChanged(true)
    f.recorder.recordFailure("register", "network")
    assertFalse(f.state().isEmpty())
  }

  @Test fun default_consent_granted_and_unknown_persisted_value_fails_closed() {
    val f = Fixture()
    assertEquals(ComRaidConsent.GRANTED, f.settings.consent())
    f.kv.set("consent", "weird")
    assertEquals(ComRaidConsent.NOT_GRANTED, f.settings.consent())
  }

  @Test fun consent_changed_between_seal_and_send_is_honoured() {
    val f = Fixture()
    f.recorder.recordFailure("register", "network")
    f.transport.response = {
      f.settings.setConsent(ComRaidConsent.PENDING)
      com.comraid.android.internal.HttpResponse(503, "")
    }
    f.uploader.flush()
    f.transport.requests.clear()
    f.uploader.flush()
    assertTrue(f.transport.requests.isEmpty())
  }

  // ---- rate cap ----

  @Test fun daily_record_cap_overflows_into_aggregate_bucket() {
    val f = Fixture()
    f.settings.setCaps(3, 50)
    repeat(10) { f.recorder.recordFailure("register", "http_server", 500 + it) }
    val s = f.state()
    assertEquals(4, s.failures.size) // 3 records + 1 overflow
    val o = s.failures.values.single { it.errorClass == "overflow" }
    assertEquals(7L, o.count)
    // existing records still merge without consuming cap
    f.recorder.recordFailure("register", "http_server", 500)
    assertEquals(2L, f.state().failures.values.first { it.httpStatus == 500 }.count)
    // counters unaffected by the cap
    assertEquals(11L, f.state().counters.values.single().failures)
  }

  @Test fun cap_resets_next_day() {
    val f = Fixture()
    f.settings.setCaps(1, 50)
    f.recorder.recordFailure("register", "network")
    f.recorder.recordFailure("session", "network")
    assertTrue(f.state().failures.values.any { it.errorClass == "overflow" })
    f.now += 86_400_000L
    f.recorder.recordFailure("push_receive", "network")
    assertTrue(f.state().failures.values.any { it.operation == "push_receive" && it.errorClass == "network" })
  }

  @Test fun store_is_bounded() {
    val f = Fixture()
    f.settings.setCaps(100000, 50)
    for (i in 0 until 400) {
      f.now += 3_600_000L
      f.recorder.recordFailure("register", "http_server", 100 + (i % 450))
    }
    val s = f.state()
    assertTrue(s.counters.size <= DiagnosticsRecorder.MAX_STORED_COUNTERS)
    assertTrue(s.failures.size <= DiagnosticsRecorder.MAX_STORED_FAILURES + 1)
  }

  @Test fun counts_are_clamped() {
    val s = DiagnosticsState.fromJson(
      """{"counters":[{"op":"register","w":0,"a":99999999999,"s":-5,"f":1,"d":{}}],"failures":[]}"""
    )
    val c = s.counters.values.single()
    assertEquals(1_000_000L, c.attempts)
    assertEquals(0L, c.successes)
  }

  // ---- cold process ----

  @Test fun cold_process_recorder_uses_only_persisted_state() {
    val kv = MemKv()
    val a = Fixture(kv = kv)
    a.settings.setConsent(ComRaidConsent.PENDING)
    // a "new process": brand-new objects over the same persisted store
    val b = Fixture(kv = kv)
    assertEquals(ComRaidConsent.PENDING, b.settings.consent())
    b.recorder.recordFailure("push_receive", "platform")
    val c = Fixture(kv = kv)
    assertEquals("platform", c.state().failures.values.single().errorClass)
  }

  @Test fun schedules_flush_throttled() {
    val f = Fixture()
    f.recorder.recordSuccess("register")
    f.recorder.recordSuccess("register")
    assertEquals(1, f.scheduled.size)
    f.now += 16 * 60_000L
    f.recorder.recordSuccess("register")
    assertEquals(2, f.scheduled.size)
    f.recorder.onConsentChanged(ComRaidConsent.PENDING)
    f.now += 16 * 60_000L
    f.recorder.recordSuccess("register")
    assertEquals(2, f.scheduled.size)
  }
}
