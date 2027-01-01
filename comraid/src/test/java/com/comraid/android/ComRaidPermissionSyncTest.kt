package com.comraid.android

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.TokenProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Seam: public register / token sync / foreground / permission prompt, observed on the
 * mobile HTTP bodies (`authorization_status`, `notifications_enabled`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class ComRaidPermissionSyncTest {
  private lateinit var context: Context
  private lateinit var transport: RecordingTransport
  private lateinit var store: InMemorySubscriptionStore
  private lateinit var tokens: FakeTokenProvider
  private var nowMs = 1_000_000L

  @Before
  fun setUp() {
    ComRaid.resetForTests()
    context = RuntimeEnvironment.getApplication()
    transport = RecordingTransport()
    store = InMemorySubscriptionStore()
    tokens = FakeTokenProvider("fcm-token-1")
    nowMs = 1_000_000L
    context.getSharedPreferences("comraid_notification_permission", Context.MODE_PRIVATE)
      .edit()
      .clear()
      .commit()
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = 1),
      transport = transport,
      tokenProvider = tokens,
      subscriptionStore = store,
      clock = { nowMs },
      context = context
    )
  }

  @Test
  fun configuring_with_the_app_already_open_reports_the_permission() {
    ComRaid.resetForTests()
    store.save(subscriptionId = "sub-1", credential = "cred-1")
    denyNotifications()
    ComRaid.watchActivities(context)
    Robolectric.buildActivity(Activity::class.java).setup()

    configureLate()

    val deadline = System.currentTimeMillis() + 5_000
    while (sessionPosts().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
    val body = JSONObject(sessionPosts().single().body!!)
    assertEquals(false, body.getBoolean("notifications_enabled"))
  }

  @Test
  fun configuring_before_any_screen_records_no_session() {
    ComRaid.resetForTests()
    store.save(subscriptionId = "sub-1", credential = "cred-1")
    ComRaid.watchActivities(context)

    configureLate()
    Thread.sleep(200)

    assertTrue(sessionPosts().isEmpty())
  }

  private fun configureLate() {
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = 1),
      transport = transport,
      tokenProvider = tokens,
      subscriptionStore = store,
      clock = { nowMs },
      context = context
    )
    ComRaid.catchUpWithForegroundForTests(context)
  }

  @Test
  fun register_sends_authorized_when_notifications_are_enabled() {
    grantNotifications()
    transport.nextResponse = REGISTERED

    registerOffMain()

    val body = JSONObject(registerPosts().single().body!!)
    assertEquals("authorized", body.getString("authorization_status"))
    assertTrue(body.getBoolean("notifications_enabled"))
  }

  @Test
  fun register_sends_notDetermined_when_permission_was_never_requested() {
    denyNotifications()
    transport.nextResponse = REGISTERED

    registerOffMain()

    val body = JSONObject(registerPosts().single().body!!)
    assertEquals("notDetermined", body.getString("authorization_status"))
    assertEquals(false, body.getBoolean("notifications_enabled"))
  }

  @Test
  fun token_sync_sends_current_permission_fields() {
    grantNotifications()
    store.save(subscriptionId = "sub-1", credential = "cred-1")
    tokens.token = "fcm-token-2"
    transport.nextResponse = TOKEN_REPLACED

    ComRaid.onPushTokenRefresh()

    val body = JSONObject(tokenPosts().single().body!!)
    assertEquals("authorized", body.getString("authorization_status"))
    assertTrue(body.getBoolean("notifications_enabled"))
  }

  @Test
  fun foreground_sends_permission_when_changed_even_if_session_is_debounced() {
    grantNotifications()
    registerOffMain()
    disableNotificationsInSettings()
    transport.requests.clear()

    ComRaid.handleAppBackgroundForTests()
    nowMs += 5 * 60 * 1000L
    ComRaid.handleAppForegroundForTests()

    assertTrue("session POST must stay debounced", sessionPosts().isEmpty())
    val reported = permissionReports().firstOrNull()
      ?: throw AssertionError("foreground must report the changed permission")
    val body = JSONObject(reported.body!!)
    assertEquals("denied", body.getString("authorization_status"))
    assertEquals(false, body.getBoolean("notifications_enabled"))
  }

  @Test
  fun foreground_skips_permission_report_when_unchanged_and_session_is_debounced() {
    grantNotifications()
    registerOffMain()
    transport.requests.clear()

    ComRaid.handleAppBackgroundForTests()
    nowMs += 5 * 60 * 1000L
    ComRaid.handleAppForegroundForTests()

    assertTrue(sessionPosts().isEmpty())
    assertTrue(permissionReports().isEmpty())
  }

  @Test
  fun foreground_session_includes_permission_when_session_is_due() {
    grantNotifications()
    store.save(subscriptionId = "sub-1", credential = "cred-1")
    transport.nextResponse = SESSION

    ComRaid.handleAppForegroundForTests()

    val body = JSONObject(sessionPosts().single().body!!)
    assertEquals("authorized", body.getString("authorization_status"))
    assertTrue(body.getBoolean("notifications_enabled"))
  }

  @Test
  fun permission_prompt_deny_reports_denied_when_subscription_exists() {
    denyNotifications()
    store.save(subscriptionId = "sub-1", credential = "cred-1")
    transport.nextResponse = REFRESHED
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    val results = mutableListOf<Boolean>()

    Handler(Looper.getMainLooper()).post {
      ComRaid.requestPermission(activity) { results += it }
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    ComRaid.onRequestPermissionsResult(24_601, intArrayOf(PackageManager.PERMISSION_DENIED))
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    awaitPermissionReport()

    assertEquals(listOf(false), results)
    assertEquals("sub-1", store.subscriptionId)
    assertEquals("cred-1", store.credential)
    assertTrue(transport.requests.none { it.path.endsWith("/logout") })
    val body = JSONObject(permissionReports().last().body!!)
    assertEquals("denied", body.getString("authorization_status"))
    assertEquals(false, body.getBoolean("notifications_enabled"))
  }

  @Test
  fun report_notification_permission_sends_fields_without_registering() {
    grantNotifications()
    store.save(subscriptionId = "sub-1", credential = "cred-1")
    transport.nextResponse = REFRESHED

    ComRaid.reportNotificationPermission()
    awaitPermissionReport()

    assertEquals("sub-1", store.subscriptionId)
    assertEquals("cred-1", store.credential)
    val reported = permissionReports().last()
    assertEquals("/mobile/subscriptions", reported.path)
    val body = JSONObject(reported.body!!)
    assertEquals("authorized", body.getString("authorization_status"))
    assertTrue(body.getBoolean("notifications_enabled"))
    assertTrue(sessionPosts().isEmpty())
  }

  @Test
  fun report_notification_permission_without_subscription_does_not_register() {
    grantNotifications()

    ComRaid.reportNotificationPermission()
    Thread.sleep(200)

    assertTrue(registerPosts().isEmpty())
    assertTrue(permissionReports().isEmpty())
  }

  @Test
  fun permission_prompt_grant_reports_authorized() {
    denyNotifications()
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    val results = mutableListOf<Boolean>()

    Handler(Looper.getMainLooper()).post {
      ComRaid.requestPermission(activity) { results += it }
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    grantNotifications()
    ComRaid.onRequestPermissionsResult(24_601, intArrayOf(PackageManager.PERMISSION_GRANTED))

    val deadline = System.currentTimeMillis() + 5_000
    while (results.isEmpty() && System.currentTimeMillis() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(10)
    }
    assertEquals(listOf(true), results)
    val body = JSONObject(registerPosts().single().body!!)
    assertEquals("authorized", body.getString("authorization_status"))
    assertTrue(body.getBoolean("notifications_enabled"))
  }

  private fun tokenPosts(): List<HttpRequest> =
    synchronized(transport.requests) { transport.requests.filter { it.path.endsWith("/token") } }

  private fun sessionPosts(): List<HttpRequest> =
    synchronized(transport.requests) { transport.requests.filter { it.path.endsWith("/session") } }

  private fun permissionReports(): List<HttpRequest> = synchronized(transport.requests) {
    transport.requests.filter { request ->
      val body = request.body ?: return@filter false
      body.contains("authorization_status") && body.contains("notifications_enabled")
    }
  }

  private fun awaitPermissionReport(timeoutMs: Long = 5_000): HttpRequest {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      permissionReports().lastOrNull()?.let { return it }
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(10)
    }
    throw AssertionError("no permission report was recorded")
  }

  private fun grantNotifications() {
    shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
  }

  private fun denyNotifications() {
    shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
  }

  private fun disableNotificationsInSettings() {
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
  }

  private fun registerOffMain() {
    var error: Throwable? = null
    val thread = Thread { error = runCatching { ComRaid.registerBlocking() }.exceptionOrNull() }
    thread.start()
    thread.join()
    error?.let { throw it }
  }

  private fun registerPosts(): List<HttpRequest> =
    synchronized(transport.requests) { transport.requests.filter { it.path == "/mobile/subscriptions" } }

  private class RecordingTransport : HttpTransport {
    val requests: MutableList<HttpRequest> = java.util.Collections.synchronizedList(mutableListOf())

    @Volatile var nextResponse: HttpResponse? = null

    override fun execute(request: HttpRequest): HttpResponse {
      requests += request
      return nextResponse ?: when {
        request.path == "/mobile/subscriptions" -> REGISTERED
        request.path.endsWith("/token") -> TOKEN_REPLACED
        request.path.endsWith("/session") -> SESSION
        request.path.contains("/in-app-messages") -> HttpResponse(200, """{"messages":[]}""")
        else -> HttpResponse(200, "{}")
      }
    }
  }

  private class FakeTokenProvider(var token: String) : TokenProvider {
    override fun currentToken(): String = token
  }

  private companion object {
    /** What the server answers when the stored credential still holds the Subscription. */
    val REFRESHED = HttpResponse(200, """{"subscription_id":"sub-1","anonymous":false}""")

    val REGISTERED = HttpResponse(
      201,
      """{"subscription_id":"sub-new","subscription_credential":"cred-new","channel":"push","anonymous":true,"platform":"android","provider":"fcm"}"""
    )
    val TOKEN_REPLACED = HttpResponse(
      200,
      """{"subscription_id":"sub-1","anonymous":true,"platform":"android","provider":"fcm","verified":false,"token_version":2}"""
    )
    val SESSION = HttpResponse(
      200,
      """{"subscription_id":"sub-1","session_count":2,"last_seen_at":"2026-01-01T00:00:00Z"}"""
    )
  }
}
