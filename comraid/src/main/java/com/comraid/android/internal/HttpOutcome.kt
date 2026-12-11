package com.comraid.android.internal

import java.io.IOException
import java.net.SocketTimeoutException
import org.json.JSONException
import org.json.JSONObject

/**
 * The single internal result of one HTTP exchange: did it work, is it worth retrying, and how to
 * classify it. Built only by [HttpOutcome.fromResponse] / [HttpOutcome.fromException] so the
 * retry / drop / refuse decision lives in one place.
 *
 * [serverErrorCode] is the `error.code` of the standard error body. The message is never kept.
 * [errorClass] is a wire error class (`network`, `timeout`, `http_client`, `http_server`,
 * `rate_limited`, `auth`, `parse`, `unknown`, ...); null on success.
 * [retryAfterMs] is the server's `Retry-After` (delta seconds) in milliseconds, when present.
 */
internal data class HttpOutcome(
  val success: Boolean,
  val httpStatus: Int?,
  val retryable: Boolean,
  val serverErrorCode: String?,
  val errorClass: String?,
  val retryAfterMs: Long? = null
) {
  companion object {
    const val NETWORK = "network"
    const val TIMEOUT = "timeout"
    const val HTTP_CLIENT = "http_client"
    const val HTTP_SERVER = "http_server"
    const val RATE_LIMITED = "rate_limited"
    const val AUTH = "auth"
    const val PARSE = "parse"
    const val UNKNOWN = "unknown"

    /** Classify an HTTP response. 2xx is success; 429 and 5xx retry; other 4xx are final. */
    fun fromResponse(response: HttpResponse): HttpOutcome = fromStatus(
      statusCode = response.statusCode,
      body = response.body,
      headers = response.headers
    )

    fun fromStatus(statusCode: Int, body: String? = null, headers: Map<String, String> = emptyMap()): HttpOutcome {
      if (statusCode in 200..299) {
        return HttpOutcome(true, statusCode, retryable = false, serverErrorCode = null, errorClass = null)
      }
      val retryAfter = if (statusCode == 429 || statusCode >= 500) {
        headers.entries
          .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
          ?.value
          ?.trim()
          ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
          ?.toLongOrNull()
          ?.let { it * 1000L }
      } else {
        null
      }
      val errorClass = when {
        statusCode == 429 -> RATE_LIMITED
        statusCode == 401 || statusCode == 403 -> AUTH
        statusCode in 400..499 -> HTTP_CLIENT
        statusCode >= 500 -> HTTP_SERVER
        else -> UNKNOWN
      }
      // Anything that is neither success nor a final 4xx (1xx/3xx, 429, 5xx) is worth retrying.
      val retryable = !(statusCode in 400..499 && statusCode != 429)
      return HttpOutcome(
        success = false,
        httpStatus = statusCode,
        retryable = retryable,
        serverErrorCode = parseErrorCode(body),
        errorClass = errorClass,
        retryAfterMs = retryAfter
      )
    }

    /** Classify a transport-level failure (no HTTP status). Always worth retrying. */
    fun fromException(error: Throwable): HttpOutcome {
      val errorClass = when (error) {
        is SocketTimeoutException -> TIMEOUT
        is IOException -> NETWORK
        is JSONException -> PARSE
        else -> UNKNOWN
      }
      return HttpOutcome(false, null, retryable = true, serverErrorCode = null, errorClass = errorClass)
    }

    /** `{"error":{"code":"..","message":".."}}` -> code only. Never returns the message. */
    fun parseErrorCode(body: String?): String? {
      if (body.isNullOrBlank()) return null
      return try {
        JSONObject(body).optJSONObject("error")?.optString("code")?.takeIf { it.isNotBlank() }
      } catch (_: Exception) {
        null
      }
    }
  }
}
