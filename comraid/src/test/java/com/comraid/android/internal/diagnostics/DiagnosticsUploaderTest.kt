@file:Suppress("ktlint:standard:no-wildcard-imports")

package com.comraid.android.internal.diagnostics

import com.comraid.android.ComRaidConsent
import com.comraid.android.internal.HttpResponse
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiagnosticsUploaderTest {
  private fun seed(f: Fixture) {
    f.recorder.recordSuccess("register")
    f.recorder.recordFailure("register", "http_server", 503)
  }

  @Test fun wire_format_and_headers() {
    val f = Fixture()
    seed(f)
    assertEquals(FlushStatus.DONE, f.uploader.flush())
    val req = f.transport.requests.single()
    assertEquals("POST", req.method)
    assertEquals("/mobile/diagnostics", req.path)
    assertEquals("cr_app_pub", req.headers["X-ComRaid-App-Id"])
    assertEquals("ComRaid-Android/0.1.0", req.headers["User-Agent"])
    assertEquals("android/0.1.0", req.headers["X-ComRaid-SDK"])
    val b = JSONObject(req.body!!)
    assertEquals(1, b.getInt("schema_version"))
    assertEquals("batch-0", b.getString("batch_id"))
    assertEquals("android", b.getJSONObject("sdk").getString("platform"))
    assertTrue(b.getString("sent_at").matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ""")))
    val c = b.getJSONArray("counters").getJSONObject(0)
    assertEquals(2, c.getInt("attempts"))
    assertEquals(1, c.getInt("successes"))
    assertEquals(1, c.getInt("failures"))
    assertTrue(c.getString("window_start").endsWith(":00:00Z"))
    assertEquals(
      setOf("sdk_version", "android_version", "manufacturer", "model", "app_version"),
      c.getJSONObject("dims").keys().asSequence().toSet()
    )
    val fl = b.getJSONArray("failures").getJSONObject(0)
    assertEquals("http_server", fl.getString("error_class"))
    assertEquals(503, fl.getInt("http_status"))
    assertEquals(1, fl.getInt("count"))
    assertFalse(b.has("app_id"))
    assertFalse(f.kv.dump().contains("batch-0") && f.storage.hasPending())
    assertTrue(f.state().isEmpty())
    assertFalse(f.storage.hasPending())
  }

  @Test fun http_status_omitted_when_absent() {
    val f = Fixture()
    f.recorder.recordFailure("register", "network")
    f.uploader.flush()
    assertFalse(JSONObject(f.transport.requests.single().body!!).getJSONArray("failures").getJSONObject(0).has("http_status"))
  }

  @Test fun nothing_to_send_makes_no_request() {
    val f = Fixture()
    f.uploader.flush()
    assertTrue(f.transport.requests.isEmpty())
  }

  @Test fun not_configured_keeps_data() {
    val f = Fixture()
    seed(f)
    val u = DiagnosticsUploader(f.settings, f.storage, { null }, "0.1.0", { f.now })
    assertEquals(FlushStatus.NOTHING_TO_SEND, u.flush())
    assertFalse(f.state().isEmpty())
  }

  @Test fun status_400_and_413_drop_batch_without_retry() {
    for (code in listOf(400, 413, 404)) {
      val f = Fixture()
      seed(f)
      f.transport.response = { HttpResponse(code, "") }
      assertEquals(FlushStatus.DONE, f.uploader.flush())
      assertFalse(f.storage.hasPending())
      f.transport.requests.clear()
      f.uploader.flush()
      assertTrue(f.transport.requests.isEmpty())
    }
  }

  @Test fun status_5xx_and_network_keep_and_retry_later_same_batch_id() {
    val f = Fixture()
    seed(f)
    f.transport.response = { HttpResponse(503, "") }
    assertEquals(FlushStatus.RETRY_LATER, f.uploader.flush())
    assertTrue(f.storage.hasPending())
    f.uploader.flush() // backed off: not yet due
    assertEquals(1, f.transport.requests.size)
    f.now += 24 * 3_600_000L
    f.transport.response = { HttpResponse(202, "") }
    assertEquals(FlushStatus.DONE, f.uploader.flush())
    assertEquals(2, f.transport.requests.size)
    assertEquals(
      JSONObject(f.transport.requests[0].body!!).getString("batch_id"),
      JSONObject(f.transport.requests[1].body!!).getString("batch_id")
    )
    assertFalse(f.storage.hasPending())

    val g = Fixture()
    seed(g)
    g.transport.throwable = IOException("down")
    assertEquals(FlushStatus.RETRY_LATER, g.uploader.flush())
    assertTrue(g.storage.hasPending())
  }

  @Test fun status_429_honours_retry_after() {
    val f = Fixture()
    seed(f)
    f.transport.response = { HttpResponse(429, "", mapOf("retry-after" to "120")) }
    assertEquals(FlushStatus.RETRY_LATER, f.uploader.flush())
    f.now += 119_000
    f.uploader.flush()
    assertEquals(1, f.transport.requests.size)
    f.now += 2_000
    f.transport.response = { HttpResponse(202, "") }
    f.uploader.flush()
    assertEquals(2, f.transport.requests.size)
  }

  @Test fun new_data_during_backoff_is_sealed_into_a_new_batch() {
    val f = Fixture()
    seed(f)
    f.transport.response = { HttpResponse(503, "") }
    f.uploader.flush()
    f.recorder.recordFailure("session", "network")
    f.uploader.flush()
    assertEquals(2, f.storage.withPending { it.size })
  }

  @Test fun batches_respect_entry_and_size_limits() {
    val f = Fixture()
    f.settings.setCaps(1_000_000, 50)
    // many distinct windows -> counters; bounded store keeps MAX_STORED_COUNTERS
    for (i in 0 until 300) {
      f.now += 3_600_000L
      f.recorder.recordSuccess("register")
    }
    for (i in 0 until 200) f.recorder.recordFailure("register", "http_server", 200 + i)
    f.uploader.flush()
    assertTrue(f.transport.requests.size >= 2)
    f.transport.requests.forEach {
      val b = JSONObject(it.body!!)
      assertTrue(b.getJSONArray("counters").length() <= 200)
      assertTrue(b.getJSONArray("failures").length() <= 200)
      assertTrue(it.body!!.toByteArray().size < 64 * 1024)
    }
    assertEquals(f.transport.requests.size, f.transport.requests.map { JSONObject(it.body!!).getString("batch_id") }.toSet().size)
  }

  @Test fun daily_batch_cap_keeps_remaining_batches() {
    val f = Fixture()
    f.settings.setCaps(1000, 1)
    f.transport.response = { HttpResponse(202, "") }
    f.recorder.recordFailure("a_b", "network")
    f.uploader.flush()
    f.recorder.recordFailure("c_d", "network")
    f.uploader.flush()
    assertEquals(1, f.transport.requests.size)
    assertTrue(f.storage.hasPending())
    f.now += 86_400_000L
    f.uploader.flush()
    assertEquals(2, f.transport.requests.size)
    assertFalse(f.storage.hasPending())
  }

  @Test fun pending_queue_is_bounded() {
    val f = Fixture()
    f.transport.response = { HttpResponse(503, "") }
    f.settings.setCaps(1000, 100000)
    for (i in 0 until 40) {
      f.recorder.recordFailure("register", "network")
      f.now += 1
      f.uploader.flush()
    }
    assertTrue(f.storage.withPending { it.size } <= DiagnosticsUploader.MAX_PENDING_BATCHES)
  }

  @Test fun not_granted_at_send_time_sends_nothing() {
    val f = Fixture()
    seed(f)
    f.settings.setConsent(ComRaidConsent.NOT_GRANTED)
    assertEquals(FlushStatus.NOTHING_TO_SEND, f.uploader.flush())
    assertTrue(f.transport.requests.isEmpty())
  }

  @Test fun worker_result_mapping() {
    assertEquals(androidx.work.ListenableWorker.Result.retry(), DiagnosticsFlushWorker.resultFor(FlushStatus.RETRY_LATER, 0))
    assertEquals(
      androidx.work.ListenableWorker.Result.success(),
      DiagnosticsFlushWorker.resultFor(FlushStatus.RETRY_LATER, DiagnosticsFlushWorker.MAX_RUN_ATTEMPTS)
    )
    assertEquals(androidx.work.ListenableWorker.Result.success(), DiagnosticsFlushWorker.resultFor(FlushStatus.DONE, 0))
  }
}
