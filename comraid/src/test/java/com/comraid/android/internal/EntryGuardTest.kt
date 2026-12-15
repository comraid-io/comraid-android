package com.comraid.android.internal

import android.content.Intent
import com.comraid.android.internal.diagnostics.CrashSafety
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.FakeReporter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An unexpected error at an entry point must cost at most one notification, never the host app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EntryGuardTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private lateinit var reporter: FakeReporter
  private lateinit var originalHandler: Thread.UncaughtExceptionHandler

  @Before
  fun setUp() {
    originalHandler = Thread.getDefaultUncaughtExceptionHandler() ?: Thread.UncaughtExceptionHandler { _, _ -> }
    reporter = FakeReporter()
    Diag.override = reporter
    CrashSafety.resetForTests()
  }

  @After
  fun tearDown() {
    Diag.override = null
    CrashSafety.resetForTests()
    Thread.setDefaultUncaughtExceptionHandler(originalHandler)
  }

  @Test
  fun `normal work runs and nothing is reported`() {
    var ran = false

    EntryGuard.run(app, "entry_boot") { ran = true }

    assertTrue(ran)
    assertTrue(reporter.events.isEmpty())
  }

  @Test
  fun `an unexpected error is reported by entry point and does not escape`() {
    EntryGuard.run(app, "entry_alarm") { throw IllegalStateException("boom: secret") }

    assertEquals(listOf("entry_alarm:invalid_state"), reporter.events.map { it.toString() })
  }

  @Test
  fun `running out of memory is not hidden`() {
    try {
      EntryGuard.run(app, "entry_message") { throw OutOfMemoryError() }
      fail("OutOfMemoryError must propagate")
    } catch (_: OutOfMemoryError) {
    }
    assertTrue(reporter.events.isEmpty())
  }

  @Test
  fun `a failing reporter cannot make the guard throw`() {
    Diag.override = object : com.comraid.android.internal.diagnostics.DiagnosticsReporter {
      override fun success(operation: String) = Unit
      override fun failure(operation: String, errorClass: String, httpStatus: Int?) = Unit
      override fun throwable(operation: String, t: Throwable): Unit = throw IllegalStateException("reporter broke")
    }

    EntryGuard.run(app, "entry_boot") { throw IllegalArgumentException() }
  }

  @Test
  fun `the receivers survive empty and unknown intents`() {
    ComraidBootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
    ComraidBootReceiver().onReceive(app, Intent("com.example.UNKNOWN"))
    ComraidAlarmReceiver().onReceive(app, Intent())
    ComraidNotificationStateReceiver().onReceive(app, Intent(ComraidNotificationStateReceiver.ACTION_EXPIRE))
    ComraidNotificationStateReceiver().onReceive(app, Intent(ComraidNotificationStateReceiver.ACTION_DISMISSED))
  }
}
