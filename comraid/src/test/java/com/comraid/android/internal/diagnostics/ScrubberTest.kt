@file:Suppress("ktlint:standard:no-wildcard-imports")

package com.comraid.android.internal.diagnostics

import com.comraid.android.ComRaidConsent
import com.comraid.android.ComRaidLogLevel
import java.io.IOException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ScrubberTest {
  private val secrets = listOf(
    "cr_app_secretvalue1234567890abcdef",
    "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.abc",
    "user@example.com",
    "fcm:APA91bH-secretsecretsecretsecretsecret",
    "550e8400-e29b-41d4-a716-446655440000",
    "Bearer abc",
    "x".repeat(65),
    ""
  )

  @Test fun dims_reject_secret_shaped_values() {
    secrets.forEach { assertEquals("unknown", Scrubber.dim(it)) }
    assertEquals("SM-S918B", Scrubber.dim("SM-S918B"))
    assertEquals("Pixel 8 Pro", Scrubber.dim("Pixel 8 Pro"))
    assertEquals("samsung", Scrubber.dim("Samsung", lowercase = true))
    assertEquals("2.4.1-beta+7", Scrubber.dim("2.4.1-beta+7"))
  }

  @Test fun operation_and_class_patterns() {
    assertEquals("token_refresh", Scrubber.operation("token_refresh"))
    assertNull(Scrubber.operation("Token"))
    assertNull(Scrubber.operation("a"))
    assertNull(Scrubber.operation("a".repeat(33)))
    assertEquals("unknown", Scrubber.errorClass("user@example.com"))
    assertNull(Scrubber.httpStatus(0))
    assertEquals(503, Scrubber.httpStatus(503))
  }

  @Test fun secrets_flow_check() {
    val f = Fixture(dims = Dims(secrets[0], secrets[1], secrets[2], secrets[3], secrets[4]))
    secrets.filter { it.length > 5 }.forEach { s ->
      f.recorder.recordFailure("register", s, 503)
      f.recorder.recordThrowable("register", IOException(s))
      try {
        f.recorder.track("push_receive") { throw RuntimeException(s) }
      } catch (_: RuntimeException) {}
      f.recorder.recordSuccess("session")
    }
    f.uploader.flush()
    val stored = f.kv.dump()
    val body = f.transport.requests.joinToString("\n") { it.body.orEmpty() + it.headers.values.joinToString() }
    secrets.filter { it.length > 5 }.forEach {
      assertFalse("storage leaked $it", stored.contains(it))
      assertFalse("body leaked $it", body.contains(it))
    }
    assertTrue(body.contains("unknown"))
  }

  @Test fun tampered_persisted_state_is_rescrubbed_on_load() {
    val raw = JSONObject().put(
      "counters",
      org.json.JSONArray().put(
        JSONObject().put("op", "register").put("w", 0).put("a", 1).put("s", 1).put("f", 0)
          .put("d", JSONObject().put("model", "user@example.com").put("sdk_version", "0.1.0"))
      )
    ).toString()
    val c = DiagnosticsState.fromJson(raw).counters.values.single()
    assertEquals("unknown", c.dims.model)
  }

  @Test fun public_value_types() {
    assertEquals(ComRaidConsent.GRANTED, ComRaidConsent.GRANTED)
    assertNotEquals(ComRaidConsent.GRANTED, ComRaidConsent.PENDING)
    assertTrue(ComRaidLogLevel.DEBUG.isAtLeast(ComRaidLogLevel.WARN))
    assertFalse(ComRaidLogLevel.ERROR.isAtLeast(ComRaidLogLevel.WARN))
  }

  @After fun reset() {
    DiagnosticsLog.level = ComRaidLogLevel.WARN
    DiagnosticsListeners.clear()
  }

  @Test fun logging_never_throws_without_android() {
    DiagnosticsLog.level = ComRaidLogLevel.DEBUG
    DiagnosticsLog.debug("x")
    DiagnosticsLog.warn("y")
  }
}
