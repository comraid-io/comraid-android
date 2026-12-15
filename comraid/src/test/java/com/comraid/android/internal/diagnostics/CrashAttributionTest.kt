package com.comraid.android.internal.diagnostics

import io.example.host.HostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A crash is reported only when ComRaid's own code was the code running: never a crash in the host
 * app, and never a message, a stack trace or a host class name.
 */
class CrashAttributionTest {
  private val ownDisplay = "com.comraid.android.internal.RemoteNotificationDisplay"
  private val wireName = Regex("^[a-z][a-z0-9_]{1,31}$")

  private fun <T : Throwable> T.withFrames(vararg classNames: String): T = apply {
    stackTrace = classNames.map { StackTraceElement(it, "run", "File.kt", 1) }.toTypedArray()
  }

  @Test
  fun `a crash thrown in ComRaid code is ours and is named by where and what`() {
    val error = IllegalStateException("secret message").withFrames(ownDisplay, "android.os.Handler")

    // "crash_" plus the class name is one character over the server's 32-character limit, so it is cut.
    assertEquals("crash_remote_notification_displa" to "illegal_state_exception", CrashAttribution.describe(error))
  }

  @Test
  fun `a platform error raised because of what ComRaid did is ours`() {
    val error = SecurityException("no").withFrames(
      "android.app.NotificationManager",
      "com.comraid.android.internal.LocalNotifications\$Companion",
      "android.os.Handler"
    )

    assertEquals("crash_local_notifications" to "security_exception", CrashAttribution.describe(error))
  }

  @Test
  fun `a crash in a listener the host wrote is not ours`() {
    val error = HostException("host bug").withFrames("io.example.host.PushListener", "com.comraid.android.ComRaid", "android.os.Handler")

    assertNull(CrashAttribution.describe(error))
    assertFalse(CrashAttribution.isOurs(error))
  }

  @Test
  fun `a ComRaid crash wrapped in a host exception is still found through the cause chain`() {
    val inner = NullPointerException().withFrames(ownDisplay)
    val outer = RuntimeException("wrapped", inner).withFrames("io.example.host.Wrapper")

    assertEquals("crash_remote_notification_displa" to "null_pointer_exception", CrashAttribution.describe(outer))
  }

  @Test
  fun `a crash with no ComRaid frame, or no frames at all, is not ours`() {
    assertNull(CrashAttribution.describe(IllegalStateException().withFrames("android.os.Looper", "java.lang.Thread")))
    assertNull(CrashAttribution.describe(IllegalStateException().withFrames()))
    assertNull(CrashAttribution.describe(IllegalStateException().withFrames("io.example.host.Home")))
  }

  @Test
  fun `the name of a host exception class never leaves the phone`() {
    val error = HostException("x").withFrames(ownDisplay)

    assertEquals("other", CrashAttribution.describe(error)?.second)
  }

  @Test
  fun `names always fit what the server accepts`() {
    val longArea = "com.comraid.android.internal.AVeryLongClassNameThatWouldOverflowTheOperationLimit"
    listOf(
      ArrayIndexOutOfBoundsException().withFrames(ownDisplay),
      IllegalArgumentException().withFrames(longArea),
      UnsupportedOperationException().withFrames("com.comraid.android.internal.X")
    ).forEach { error ->
      val (operation, errorClass) = CrashAttribution.describe(error)!!
      assertTrue(operation, wireName.matches(operation))
      assertTrue(errorClass, wireName.matches(errorClass))
    }
  }

  @Test(timeout = 5_000)
  fun `a loop in the cause chain does not hang`() {
    val a = RuntimeException("a").withFrames("io.example.host.A")
    val b = RuntimeException("b").withFrames("io.example.host.B")
    a.initCause(b)
    b.initCause(a)

    assertNull(CrashAttribution.describe(a))
  }

  @Test
  fun `the message is never part of what is reported`() {
    val error = IllegalStateException("token=abc123 user=jane@example.com").withFrames(ownDisplay)
    val (operation, errorClass) = CrashAttribution.describe(error)!!

    assertNotNull(operation)
    assertFalse("$operation$errorClass".contains("abc123"))
    assertFalse("$operation$errorClass".contains("jane"))
  }
}
