package com.comraid.android.internal.diagnostics

/**
 * Decides whether a crash is ComRaid's, and names it with only what the diagnostics wire accepts.
 * A message is never read, and a host app's own class names never leave the device.
 *
 * The rule is the first frame of a stack trace that is not the platform or a well-known library.
 * If that frame is ComRaid's, the crash is ours: the platform threw because of something ComRaid
 * did. If it is the host's (a listener the host wrote threw, say), it is not, and nothing is saved.
 */
internal object CrashAttribution {
  private const val OWN_PACKAGE = "com.comraid.android."
  private const val MAX_CAUSE_DEPTH = 8
  private const val MAX_NAME = 32

  /** Packages whose frames are skipped when looking for the code that was really running. */
  private val PLATFORM = listOf(
    "java.", "javax.", "android.", "androidx.", "dalvik.", "libcore.", "sun.", "com.android.",
    "kotlin.", "kotlinx.", "org.json.", "com.google.android.gms.", "com.google.firebase."
  )

  /** Exception classes whose names are safe to report: the platform's, Kotlin's and ComRaid's own. */
  private val KNOWN_EXCEPTIONS = PLATFORM + OWN_PACKAGE

  /** `(operation, errorClass)` for a ComRaid crash, or null when the crash is not provably ours. */
  fun describe(error: Throwable): Pair<String, String>? {
    val seen = java.util.IdentityHashMap<Throwable, Unit>()
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH && seen.put(current, Unit) == null) {
      val frame = firstRealFrame(current)
      if (frame != null && frame.className.startsWith(OWN_PACKAGE)) {
        return "crash_" + snake(areaOf(frame.className)).take(MAX_NAME - "crash_".length) to errorClassOf(current)
      }
      current = current.cause
      depth++
    }
    return null
  }

  fun isOurs(error: Throwable): Boolean = describe(error) != null

  private fun firstRealFrame(t: Throwable): StackTraceElement? =
    t.stackTrace.firstOrNull { frame -> PLATFORM.none { frame.className.startsWith(it) } }

  /** `com.comraid.android.internal.RemoteNotificationDisplay$Companion` becomes `RemoteNotificationDisplay`. */
  private fun areaOf(className: String): String = className.substringAfterLast('.').substringBefore('$').ifEmpty { "unknown" }

  private fun errorClassOf(t: Throwable): String {
    val name = t.javaClass.name
    if (KNOWN_EXCEPTIONS.none { name.startsWith(it) }) return "other"
    return snake(name.substringAfterLast('.').substringAfterLast('$')).take(MAX_NAME).ifEmpty { "other" }
  }

  /** `IllegalStateException` becomes `illegal_state_exception`, matching `^[a-z][a-z0-9_]{1,31}$`. */
  private fun snake(raw: String): String {
    val out = StringBuilder()
    raw.forEachIndexed { i, c ->
      when {
        c.isUpperCase() -> {
          val previousIsLowerOrDigit = i > 0 && (raw[i - 1].isLowerCase() || raw[i - 1].isDigit())
          val startsNewWord = i > 0 && raw[i - 1].isUpperCase() && i + 1 < raw.length && raw[i + 1].isLowerCase()
          if (out.isNotEmpty() && (previousIsLowerOrDigit || startsNewWord)) out.append('_')
          out.append(c.lowercaseChar())
        }

        c.isLowerCase() || c.isDigit() -> out.append(c)

        else -> if (out.isNotEmpty() && out.last() != '_') out.append('_')
      }
    }
    val result = out.toString().trim('_')
    return if (result.isNotEmpty() && result.first().isLetter()) result else "x$result"
  }
}
