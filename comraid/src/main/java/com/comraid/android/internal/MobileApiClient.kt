package com.comraid.android.internal

import com.comraid.android.internal.diagnostics.ErrorClassifier
import com.comraid.android.models.ComRaidException
import com.comraid.android.models.DeviceProperties
import org.json.JSONObject

internal class MobileApiClient(private val appId: String, private val transport: HttpTransport) {
  fun register(
    token: String,
    properties: DeviceProperties?,
    subscriptionCredential: String? = null,
    permission: NotificationPermissionState? = null
  ): RegisterResult {
    val body = JSONObject()
      .put("platform", "android")
      .put("token", token)
      .put("provider", "fcm")
    if (!subscriptionCredential.isNullOrBlank()) {
      body.put("subscription_credential", subscriptionCredential)
    }
    putDeviceFields(body, properties)
    putPermissionFields(body, permission)
    val response = post("/mobile/subscriptions", body)
    requireSuccess(response, expected = setOf(200, 201))
    val json = JSONObject(response.body)
    val credential = if (json.has("subscription_credential") && !json.isNull("subscription_credential")) {
      json.getString("subscription_credential").takeIf { it.isNotBlank() }
    } else {
      null
    }
    return RegisterResult(
      subscriptionId = json.getString("subscription_id"),
      credential = credential
    )
  }

  fun replaceToken(
    subscriptionId: String,
    credential: String,
    token: String,
    properties: DeviceProperties?,
    permission: NotificationPermissionState? = null
  ) {
    val body = JSONObject()
      .put("token", token)
      .put("platform", "android")
      .put("provider", "fcm")
      .put("subscription_credential", credential)
    putDeviceFields(body, properties)
    putPermissionFields(body, permission)
    val response = post("/mobile/subscriptions/$subscriptionId/token", body)
    requireSuccess(response, expected = setOf(200))
  }

  fun login(subscriptionId: String, credential: String, externalUserId: String, jwt: String?) {
    val body = JSONObject()
      .put("external_user_id", externalUserId)
      .put("subscription_credential", credential)
    if (jwt != null) {
      body.put("jwt", jwt)
    }
    val response = post("/mobile/subscriptions/$subscriptionId/login", body)
    requireSuccess(response, expected = setOf(200))
  }

  fun logout(subscriptionId: String, credential: String) {
    val body = JSONObject().put("subscription_credential", credential)
    val response = post("/mobile/subscriptions/$subscriptionId/logout", body)
    requireSuccess(response, expected = setOf(200))
  }

  fun optOut(subscriptionId: String, credential: String, channel: String) {
    val body = JSONObject()
      .put("subscription_credential", credential)
      .put("channel", channel)
    val response = post("/mobile/subscriptions/$subscriptionId/opt-out", body)
    requireSuccess(response, expected = setOf(200))
  }

  fun optIn(subscriptionId: String, credential: String, channel: String) {
    val body = JSONObject()
      .put("subscription_credential", credential)
      .put("channel", channel)
    val response = post("/mobile/subscriptions/$subscriptionId/opt-in", body)
    requireSuccess(response, expected = setOf(200))
  }

  fun upsertAttributes(subscriptionId: String, credential: String, attributes: Map<String, Any?>) {
    val attrs = JSONObject()
    attributes.forEach { (key, value) -> attrs.put(key, value ?: JSONObject.NULL) }
    val body = JSONObject()
      .put("subscription_credential", credential)
      .put("attributes", attrs)
    val response = put("/mobile/subscriptions/$subscriptionId/attributes", body)
    requireSuccess(response, expected = setOf(200))
  }

  /**
   * Report that a Live activity is over on this device
   * (`POST /mobile/subscriptions/{id}/activities/{activity_id}/ended`). Returns the HTTP status so the
   * caller can tell a final refusal from something worth retrying; 204 means recorded.
   */
  fun reportActivityEnded(subscriptionId: String, credential: String, activityId: String, reason: String): Int {
    val body = JSONObject().put("subscription_credential", credential).put("reason", reason)
    return post(
      "/mobile/subscriptions/$subscriptionId/activities/${android.net.Uri.encode(activityId)}/ended",
      body
    ).statusCode
  }

  fun session(subscriptionId: String, credential: String, properties: DeviceProperties?, permission: NotificationPermissionState? = null) {
    val body = JSONObject().put("subscription_credential", credential)
    putDeviceFields(body, properties)
    putPermissionFields(body, permission)
    val response = post("/mobile/subscriptions/$subscriptionId/session", body)
    requireSuccess(response, expected = setOf(200))
  }

  fun listNotificationCategories(): List<NotificationCategory> {
    val response = transport.execute(
      HttpRequest(
        method = "GET",
        path = "/mobile/notification-categories?platform=android",
        headers = baseHeaders(),
        body = null
      )
    )
    if (response.statusCode == 304) return emptyList()
    requireSuccess(response, expected = setOf(200))
    val categories = JSONObject(response.body).optJSONArray("categories") ?: return emptyList()
    return buildList {
      for (i in 0 until categories.length()) {
        val obj = categories.optJSONObject(i) ?: continue
        val channelId = obj.optString("android_channel_id").takeIf { it.isNotBlank() } ?: continue
        add(
          NotificationCategory(
            slug = obj.optString("slug"),
            name = obj.optString("name").ifBlank { channelId },
            androidChannelId = channelId,
            androidImportance = obj.optString("android_importance").ifBlank { "default" },
            androidSound = obj.optString("android_sound").trim().takeIf { it.isNotEmpty() },
            androidLights = obj.optBoolean("android_lights"),
            androidVibration = obj.opt("android_vibration"),
            androidLockscreenVisibility = obj.optString("android_lockscreen_visibility").ifBlank { "default" },
            androidBadge = obj.optBoolean("android_badge", true)
          )
        )
      }
    }
  }

  /**
   * In-app messages this install may show now (GET /mobile/subscriptions/{id}/in-app-messages).
   * The server decides eligibility (Segment, window, opt-out, already seen); the Subscription
   * credential travels in a header because this is a GET.
   */
  fun listInAppMessages(subscriptionId: String, credential: String): List<FetchedInAppMessage> {
    val response = transport.execute(
      HttpRequest(
        method = "GET",
        path = "/mobile/subscriptions/$subscriptionId/in-app-messages",
        headers = baseHeaders() + ("X-ComRaid-Subscription-Credential" to credential),
        body = null
      )
    )
    requireSuccess(response, expected = setOf(200))
    return parseInAppMessages(JSONObject(response.body).optJSONArray("messages"))
  }

  private fun putDeviceFields(body: JSONObject, properties: DeviceProperties?) {
    if (properties == null) return
    properties.appVersion?.takeIf { it.isNotBlank() }?.let { body.put("app_version", it) }
    properties.sdkVersion?.takeIf { it.isNotBlank() }?.let { body.put("sdk_version", it) }
    properties.locale?.takeIf { it.isNotBlank() }?.let { body.put("locale", it) }
    properties.timezone?.takeIf { it.isNotBlank() }?.let { body.put("timezone", it) }
    properties.language?.takeIf { it.isNotBlank() }?.let { body.put("language", it) }
    properties.country?.takeIf { it.isNotBlank() }?.let { body.put("country", it) }
    val device = JSONObject()
    properties.os?.takeIf { it.isNotBlank() }?.let { device.put("os", it) }
    properties.model?.takeIf { it.isNotBlank() }?.let { device.put("model", it) }
    properties.osVersion?.takeIf { it.isNotBlank() }?.let { device.put("os_version", it) }
    properties.extras.forEach { (key, value) ->
      if (value == null) device.put(key, JSONObject.NULL) else device.put(key, value)
    }
    if (device.length() > 0) {
      body.put("device", device)
    }
  }

  private fun putPermissionFields(body: JSONObject, permission: NotificationPermissionState?) {
    if (permission == null) return
    body.put("authorization_status", permission.authorizationStatus)
    body.put("notifications_enabled", permission.notificationsEnabled)
  }

  private fun baseHeaders(): Map<String, String> = mapOf("X-ComRaid-App-Id" to appId) + SdkHeaders.identification()

  private fun post(path: String, body: JSONObject): HttpResponse = transport.execute(
    HttpRequest(
      method = "POST",
      path = path,
      headers = baseHeaders(),
      body = body.toString()
    )
  )

  private fun put(path: String, body: JSONObject): HttpResponse = transport.execute(
    HttpRequest(
      method = "PUT",
      path = path,
      headers = baseHeaders(),
      body = body.toString()
    )
  )

  private fun requireSuccess(response: HttpResponse, expected: Set<Int>) {
    if (response.statusCode !in expected) {
      val message = runCatching {
        JSONObject(response.body).optJSONObject("error")?.optString("message")
      }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: "HTTP ${response.statusCode}"
      val outcome = HttpOutcome.fromResponse(response)
      throw ComRaidException.ApiError(
        message,
        response.statusCode,
        outcome.errorClass ?: ErrorClassifier.classifyHttp(response.statusCode),
        outcome.serverErrorCode
      )
    }
  }

  companion object {
    /**
     * Whether a call that sent the Subscription credential failed because that Subscription is no longer
     * Active, for example after your server detached this device. Identity verification errors (`jwt_*`)
     * and refusals (403) are not this case.
     */
    fun isSubscriptionGone(error: Throwable): Boolean {
      if (error !is ComRaidException.ApiError) return false
      return when (error.httpStatus) {
        401 -> error.serverCode == "unauthorized"
        404 -> error.serverCode == "not_found"
        409 -> error.serverCode == "subscription_inactive"
        else -> false
      }
    }
  }

  internal data class RegisterResult(val subscriptionId: String, val credential: String?)

  internal data class NotificationCategory(
    val slug: String,
    val name: String,
    val androidChannelId: String,
    val androidImportance: String,
    val androidSound: String? = null,
    val androidLights: Boolean,
    val androidVibration: Any?,
    /** `default` leaves the phone's own setting; otherwise `public`, `private` or `secret`. */
    val androidLockscreenVisibility: String = "default",
    val androidBadge: Boolean = true
  )
}
