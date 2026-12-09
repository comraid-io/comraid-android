package com.comraid.android.internal

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.comraid.android.ComRaid
import com.comraid.android.ComRaidConfiguration
import com.comraid.android.ComRaidConsent
import com.comraid.android.ComRaidDiagnostics
import com.comraid.android.ComRaidException
import com.comraid.android.ComRaidFailureEvent
import com.comraid.android.internal.diagnostics.DiagnosticsListeners
import com.comraid.android.internal.diagnostics.DiagnosticsStorage
import com.comraid.android.internal.diagnostics.DirectExecutor
import com.comraid.android.internal.diagnostics.FakeReporter
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.internal.diagnostics.PrefsDiagnosticsStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * End to end with the REAL recorder and real (Robolectric) storage: what the SDK operations write,
 * what a listener sees, what consent switches off, and that no secret ever lands on disk.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DiagnosticsEndToEndTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val store = InMemorySubscriptionStore()
  private var respond: () -> HttpResponse = { HttpResponse(201, REGISTERED) }
  private var transportFailure: Throwable? = null

  @Before fun setUp() {
    com.comraid.android.internal.diagnostics.Diag.override = null
    DiagnosticsListeners.executor = DirectExecutor
    DiagnosticsListeners.clear()
    ComRaid.resetForTests()
    configure()
  }

  @After fun tearDown() {
    DiagnosticsListeners.clear()
    ComRaid.resetForTests()
  }

  private fun configure(token: String = "fcm-token-SECRET") {
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = android.R.drawable.sym_def_app_icon),
      transport = HttpTransport { transportFailure?.let { throw it }; respond() },
      tokenProvider = TokenProvider { token },
      subscriptionStore = store,
      context = context,
    )
  }

  private fun registerOffMain(): Throwable? {
    var error: Throwable? = null
    val t = Thread { error = runCatching { ComRaid.registerBlocking() }.exceptionOrNull() }
    t.start(); t.join()
    return error
  }

  private fun state() = DiagnosticsStorage(PrefsDiagnosticsStore(context)).read { s ->
    s.counters.values.map { Triple(it.operation, it.successes, it.failures) } to
      s.failures.values.map { "${it.operation}/${it.errorClass}/${it.httpStatus}/${it.count}" }
  }

  private fun awaitState(timeoutMs: Long = 5_000, ok: (Pair<List<Triple<String, Long, Long>>, List<String>>) -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (ok(state())) return
      Thread.sleep(10)
    }
    throw AssertionError("state not reached: ${state()}")
  }

  private fun rawDiagnosticsPrefs(): String =
    context.getSharedPreferences("com.comraid.diagnostics", 0).all.toString()

  // ---- recording + listener

  @Test fun register_failure_is_stored_and_reaches_listener_with_no_secrets() {
    val events = mutableListOf<ComRaidFailureEvent>()
    ComRaidDiagnostics.addFailureListener { throw IllegalStateException("a throwing listener must not matter") }
    ComRaidDiagnostics.addFailureListener { events += it }
    respond = { HttpResponse(503, """{"error":{"code":"x","message":"Bearer eyJhbGciSECRETJWT cred-SECRET"}}""") }

    assertTrue(registerOffMain() is ComRaidException.ApiError)

    val event = events.single()
    assertEquals("register", event.operation)
    assertEquals("http_server", event.errorClass)
    assertEquals(503, event.httpStatus)
    awaitState { (counters, failures) ->
      counters.any { it.first == "register" && it.third == 1L } && failures.single().startsWith("register/http_server/503/")
    }
    val dump = rawDiagnosticsPrefs()
    for (secret in listOf("SECRET", "eyJ", "Bearer", "cr_app_test", "sub-new", "cred-")) {
      assertFalse("diagnostics storage must not contain $secret: $dump", dump.contains(secret))
    }
    assertFalse(event.toString().contains("SECRET"))
  }

  @Test fun transport_exception_message_is_never_stored() {
    transportFailure = IOException("https://user:SECRETPASS@host/path?jwt=eyJSECRET")
    assertTrue(registerOffMain() is IOException)
    awaitState { (_, failures) -> failures.any { it.startsWith("register/network/null/") } }
    assertFalse(rawDiagnosticsPrefs().contains("SECRET"))
  }

  @Test fun successes_are_counted_without_a_failure_record() {
    assertNull(registerOffMain())
    awaitState { (counters, failures) -> counters.any { it.first == "register" && it.second == 1L } && failures.isEmpty() }
    assertFalse(rawDiagnosticsPrefs().contains("SECRET"))
  }

  // ---- consent

  @Test fun not_granted_collects_nothing_but_the_listener_still_hears_it() {
    val events = mutableListOf<ComRaidFailureEvent>()
    ComRaidDiagnostics.addFailureListener { events += it }
    // Prove the pipeline works first, then switch consent off: stored data is wiped and nothing new lands.
    assertNull(registerOffMain())
    awaitState { (counters, _) -> counters.isNotEmpty() }

    ComRaidDiagnostics.setConsent(context, ComRaidConsent.NOT_GRANTED)
    respond = { HttpResponse(500, "") }
    registerOffMain()
    registerOffMain()
    Thread.sleep(400) // let the (single-threaded) recorder executor drain
    assertTrue(state().first.isEmpty())
    assertTrue(state().second.isEmpty())
    assertEquals(2, events.size)
  }

  @Test fun pending_collects_and_keeps_data() {
    ComRaidDiagnostics.setConsent(context, ComRaidConsent.PENDING)
    assertNull(registerOffMain())
    awaitState { (counters, _) -> counters.any { it.first == "register" } }
  }

  // ---- cold process push receive

  @Test fun cold_process_push_receive_records_success_without_configure() {
    ComRaid.resetForTests()
    val configuration = ComRaidConfiguration(appId = "cr_app_cold", smallIconResourceId = android.R.drawable.sym_def_app_icon)
    val helpers = BackgroundAckHelpers(
      queue = AckQueue(
        apiBaseUrl = configuration.apiBaseUrl,
        store = object : AckQueueStore {
          val m = mutableMapOf<String, String>()
          override fun get(key: String) = m[key]
          override fun set(key: String, value: String) { m[key] = value }
        },
        transport = HttpTransport { HttpResponse(200, "{}") },
        reporter = com.comraid.android.internal.diagnostics.Diag.forContext(context),
      ),
      configuration = configuration,
    )
    RemoteMessageReceive.handle(
      context = context,
      helpers = helpers,
      data = mapOf("cr_delivery_id" to "d1", "cr_attribution_token" to "tok-SECRET", "cr_data_only" to "true"),
      hasFcmNotificationBlock = false,
      appInForeground = false,
    )
    helpers.queue.flush()
    awaitState { (counters, _) ->
      counters.any { it.first == "push_receive" && it.second == 1L } && counters.any { it.first == "ack_send" && it.second == 1L }
    }
    assertFalse(rawDiagnosticsPrefs().contains("SECRET"))
  }

  @Test fun cold_process_push_with_no_persisted_configuration_records_a_failure() {
    ComRaid.resetForTests()
    FcmReceive.handle(context, mapOf("cr_delivery_id" to "d2", "cr_attribution_token" to "t"), null, null, false, false)
    awaitState { (_, failures) -> failures.any { it.startsWith("push_receive/invalid_state/") } }
  }

  // ---- push_display

  @Test fun push_display_success_and_failure_are_recorded() {
    val configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = android.R.drawable.sym_def_app_icon)
    val data = mapOf("cr_delivery_id" to "d3", "cr_attribution_token" to "t", "cr_title" to "Hello", "cr_body" to "Body")
    val worker = Thread { RemoteNotificationDisplay.show(context, configuration, data) }
    worker.start(); worker.join()
    awaitState { (counters, _) -> counters.any { it.first == "push_display" && it.second == 1L } }

    val hostile = object : ContextWrapper(context) {
      override fun getSystemService(name: String): Any? = throw SecurityException("no service with SECRET")
    }
    var thrown: Throwable? = null
    val failing = Thread { thrown = runCatching { RemoteNotificationDisplay.show(hostile, configuration, data) }.exceptionOrNull() }
    failing.start(); failing.join()
    assertTrue("behaviour unchanged: the failure still propagates", thrown is SecurityException)
    awaitState { (_, failures) -> failures.any { it.startsWith("push_display/platform/") } }
    assertFalse(rawDiagnosticsPrefs().contains("SECRET"))
  }

  // ---- storage_recovery (SubscriptionStore)

  private fun plainPrefs(name: String): SharedPreferences = context.getSharedPreferences(name, 0)

  @Test fun subscription_store_recovery_reports_success_when_recreated() {
    val reporter = FakeReporter()
    var calls = 0
    SharedPreferencesSubscriptionStore(
      preferencesFactory = { if (calls++ == 0) throw java.security.GeneralSecurityException("bad key") else plainPrefs("r1") },
      recover = {},
      reporter = reporter,
    )
    assertEquals(listOf("storage_recovery:ok"), reporter.summary(Operations.STORAGE_RECOVERY))
  }

  @Test fun subscription_store_falling_back_to_memory_reports_one_failure() {
    val reporter = FakeReporter()
    val s = SharedPreferencesSubscriptionStore(
      preferencesFactory = { throw IOException("broken") },
      recover = {},
      reporter = reporter,
    )
    s.save("a", "b")
    assertEquals(listOf("storage_recovery:storage"), reporter.summary(Operations.STORAGE_RECOVERY))
  }

  @Test fun healthy_subscription_store_reports_nothing_and_read_failure_recovery_reports_once() {
    val reporter = FakeReporter()
    SharedPreferencesSubscriptionStore({ plainPrefs("ok") }, {}, reporter)
    assertTrue(reporter.events.isEmpty())

    var calls = 0
    val broken = object : SharedPreferences by plainPrefs("broken") {
      override fun getString(key: String?, defValue: String?): String? = throw SecurityException("decrypt failed")
    }
    val s = SharedPreferencesSubscriptionStore({ if (calls++ == 0) broken else plainPrefs("fresh") }, {}, reporter)
    // open() probes and recovers during construction already; further reads are healthy.
    s.subscriptionId
    assertEquals(1, reporter.of(Operations.STORAGE_RECOVERY).size)
  }

  private companion object {
    const val REGISTERED =
      """{"subscription_id":"sub-new","subscription_credential":"cred-new","channel":"push","anonymous":true,"platform":"android","provider":"fcm"}"""
  }
}
