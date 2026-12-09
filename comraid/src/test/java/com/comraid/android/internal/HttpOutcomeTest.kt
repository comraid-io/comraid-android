package com.comraid.android.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.json.JSONException

class HttpOutcomeTest {
  @Test
  fun success_2xx() {
    for (code in listOf(200, 201, 204, 299)) {
      val o = HttpOutcome.fromStatus(code)
      assertTrue(o.success)
      assertEquals(code, o.httpStatus)
      assertFalse(o.retryable)
      assertNull(o.errorClass)
      assertNull(o.serverErrorCode)
    }
  }

  @Test
  fun statuses_map_to_wire_classes_and_retry() {
    data class Case(val status: Int, val cls: String, val retry: Boolean)
    listOf(
      Case(400, "http_client", false),
      Case(404, "http_client", false),
      Case(410, "http_client", false),
      Case(401, "auth", false),
      Case(403, "auth", false),
      Case(429, "rate_limited", true),
      Case(500, "http_server", true),
      Case(503, "http_server", true),
      Case(302, "unknown", true),
    ).forEach { c ->
      val o = HttpOutcome.fromStatus(c.status)
      assertFalse(o.success)
      assertEquals(c.status, o.httpStatus)
      assertEquals("status ${c.status}", c.cls, o.errorClass)
      assertEquals("status ${c.status}", c.retry, o.retryable)
    }
  }

  @Test
  fun error_code_is_parsed_and_message_never_kept() {
    val body = """{"error":{"code":"invalid_token","message":"secret detail"}}"""
    val o = HttpOutcome.fromStatus(400, body)
    assertEquals("invalid_token", o.serverErrorCode)
    assertFalse(o.toString().contains("secret detail"))
  }

  @Test
  fun malformed_or_missing_error_body_gives_null_code() {
    assertNull(HttpOutcome.fromStatus(500, "not json").serverErrorCode)
    assertNull(HttpOutcome.fromStatus(500, "").serverErrorCode)
    assertNull(HttpOutcome.fromStatus(500, """{"error":"x"}""").serverErrorCode)
    assertNull(HttpOutcome.fromStatus(500, """{"error":{"message":"m"}}""").serverErrorCode)
  }

  @Test
  fun retry_after_only_for_retryable_status_and_digits() {
    assertEquals(7000L, HttpOutcome.fromStatus(429, null, mapOf("retry-after" to " 7 ")).retryAfterMs)
    assertEquals(1000L, HttpOutcome.fromStatus(503, null, mapOf("Retry-After" to "1")).retryAfterMs)
    assertNull(HttpOutcome.fromStatus(429, null, mapOf("Retry-After" to "Wed, 21 Oct")).retryAfterMs)
    assertNull(HttpOutcome.fromStatus(400, null, mapOf("Retry-After" to "5")).retryAfterMs)
  }

  @Test
  fun exceptions_are_classified_and_retryable() {
    assertEquals("timeout", HttpOutcome.fromException(SocketTimeoutException()).errorClass)
    assertEquals("network", HttpOutcome.fromException(UnknownHostException()).errorClass)
    assertEquals("network", HttpOutcome.fromException(ConnectException()).errorClass)
    assertEquals("parse", HttpOutcome.fromException(JSONException("x")).errorClass)
    assertEquals("unknown", HttpOutcome.fromException(IllegalStateException()).errorClass)
    val o = HttpOutcome.fromException(SocketTimeoutException())
    assertTrue(o.retryable)
    assertFalse(o.success)
    assertNull(o.httpStatus)
  }
}
