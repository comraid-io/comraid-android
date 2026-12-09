package com.comraid.android.internal

internal data class HttpRequest(
  val method: String,
  val path: String,
  val headers: Map<String, String>,
  val body: String?,
)

internal data class HttpResponse(
  val statusCode: Int,
  val body: String,
  val headers: Map<String, String> = emptyMap(),
)

internal fun interface HttpTransport {
  fun execute(request: HttpRequest): HttpResponse
}

/** Headers identifying this SDK on every request to the backend. */
internal object SdkHeaders {
  const val USER_AGENT = "User-Agent"
  const val SDK = "X-ComRaid-SDK"

  fun identification(sdkVersion: String = SdkVersion.VALUE): Map<String, String> = mapOf(
    USER_AGENT to "ComRaid-Android/$sdkVersion",
    SDK to "android/$sdkVersion",
  )
}
