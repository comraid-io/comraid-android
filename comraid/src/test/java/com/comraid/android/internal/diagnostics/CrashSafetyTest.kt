package com.comraid.android.internal.diagnostics

import io.example.host.HostException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CrashSafetyTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val ours = IllegalStateException("x").apply {
    stackTrace = arrayOf(StackTraceElement("com.comraid.android.internal.RemoteNotificationDisplay", "show", "F.kt", 1))
  }
  private val hosts = HostException("x").apply {
    stackTrace = arrayOf(StackTraceElement("io.example.host.Home", "open", "F.kt", 1))
  }
  private lateinit var originalHandler: Thread.UncaughtExceptionHandler
  private lateinit var store: CrashReportStore
  private val passedOn = mutableListOf<Throwable>()
  private val previous = Thread.UncaughtExceptionHandler { _, t -> passedOn += t }

  @Before
  fun setUp() {
    originalHandler = Thread.getDefaultUncaughtExceptionHandler() ?: Thread.UncaughtExceptionHandler { _, _ -> }
    store = CrashReportStore(Files.createTempDirectory("comraid-crash").toFile())
    CrashSafety.resetForTests()
  }

  @After
  fun tearDown() {
    CrashSafety.resetForTests()
    Thread.setDefaultUncaughtExceptionHandler(originalHandler)
  }

  private fun handler(collecting: () -> Boolean = { true }, previous: Thread.UncaughtExceptionHandler? = this.previous) =
    CrashHandler(collecting, store, previous, sdkVersion = "9.9.9", clock = { 1234L })

  @Test
  fun `a ComRaid crash is saved and then passed on to the previous handler`() {
    handler().uncaughtException(Thread.currentThread(), ours)

    assertEquals(CrashReport("crash_remote_notification_displa", "illegal_state_exception", "9.9.9", 1234L), store.takePending())
    assertEquals(listOf<Throwable>(ours), passedOn)
  }

  @Test
  fun `a crash in the host app is not saved but is still passed on`() {
    handler().uncaughtException(Thread.currentThread(), hosts)

    assertNull(store.takePending())
    assertEquals(listOf<Throwable>(hosts), passedOn)
  }

  @Test
  fun `nothing is saved when diagnostics collection is off`() {
    handler(collecting = { false }).uncaughtException(Thread.currentThread(), ours)

    assertNull(store.takePending())
    assertEquals(listOf<Throwable>(ours), passedOn)
  }

  @Test
  fun `the previous handler still runs when saving fails`() {
    handler(collecting = { throw IllegalStateException("settings unreadable") }).uncaughtException(Thread.currentThread(), ours)

    assertEquals(listOf<Throwable>(ours), passedOn)
  }

  @Test
  fun `no previous handler is fine`() {
    handler(previous = null).uncaughtException(Thread.currentThread(), ours)

    assertNotNull(store.takePending())
  }

  @Test
  fun `a saved crash is reported once, then forgotten`() {
    val reporter = FakeReporter()
    CrashReportStore(app.noBackupFilesDir).save(CrashReport("crash_local_notifications", "security_exception", "9.9.9", 1L))

    CrashSafety.flushPending(app, reporter, sdkVersion = "9.9.9")
    CrashSafety.flushPending(app, reporter, sdkVersion = "9.9.9")

    assertEquals(listOf("crash_local_notifications:security_exception"), reporter.events.map { it.toString() })
  }

  @Test
  fun `a crash from an older SDK version is dropped, not filed under the new one`() {
    val reporter = FakeReporter()
    CrashReportStore(app.noBackupFilesDir).save(CrashReport("crash_local_notifications", "security_exception", "0.2.0", 1L))

    CrashSafety.flushPending(app, reporter, sdkVersion = "0.3.0")

    assertTrue(reporter.events.isEmpty())
    assertNull(CrashReportStore(app.noBackupFilesDir).takePending())
  }

  @Test
  fun `a damaged or tampered file is never sent`() {
    listOf("", "garbage", "bad op!\nunknown\n1.0.0\n1", "crash_x\nBad Class\n1.0.0\n1", "crash_x\nunknown\n1.0.0\nnot-a-number").forEach {
      assertNull(it, CrashReport.decode(it))
    }
  }

  @Test
  fun `start installs one handler that keeps the previous one, however often it is called`() {
    Thread.setDefaultUncaughtExceptionHandler(previous)

    CrashSafety.start(app)
    val installed = Thread.getDefaultUncaughtExceptionHandler()
    CrashSafety.start(app)

    assertTrue(installed is CrashHandler)
    assertSame(installed, Thread.getDefaultUncaughtExceptionHandler())
    assertSame(previous, (installed as CrashHandler).previous)
  }
}
