package com.comraid.android.internal.diagnostics

import com.comraid.android.models.ComRaidException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.json.JSONException

/** Maps a Throwable to an error class by TYPE only. The message is never read. */
internal object ErrorClassifier {
  const val NETWORK = "network"
  const val TIMEOUT = "timeout"
  const val HTTP_CLIENT = "http_client"
  const val HTTP_SERVER = "http_server"
  const val RATE_LIMITED = "rate_limited"
  const val AUTH = "auth"
  const val PARSE = "parse"
  const val STORAGE = "storage"
  const val PLATFORM = "platform"
  const val INVALID_STATE = "invalid_state"

  /** FCM dropped messages that were waiting for the phone (more than 100 pending, or offline over a month). */
  const val MESSAGES_DELETED = "messages_deleted"
  const val UNKNOWN = "unknown"

  fun classify(t: Throwable): String = when {
    t is SocketTimeoutException -> TIMEOUT
    t is UnknownHostException || t is ConnectException || t is NoRouteToHostException || t is SSLException -> NETWORK
    t is JSONException || t is NumberFormatException -> PARSE
    t is ComRaidException -> INVALID_STATE
    t is SecurityException -> PLATFORM
    t.javaClass.name.startsWith("android.database.") -> STORAGE
    t is IOException -> NETWORK
    t is IllegalStateException -> INVALID_STATE
    else -> UNKNOWN
  }

  fun classifyHttp(status: Int): String = when {
    status == 429 -> RATE_LIMITED
    status == 401 || status == 403 -> AUTH
    status in 400..499 -> HTTP_CLIENT
    status in 500..599 -> HTTP_SERVER
    else -> UNKNOWN
  }

  /** True for cooperative cancellation, which is not a failure. */
  fun isCancellation(t: Throwable): Boolean {
    var c: Class<*>? = t.javaClass
    while (c != null) {
      if (c.name == "java.util.concurrent.CancellationException") return true
      c = c.superclass
    }
    return false
  }
}
