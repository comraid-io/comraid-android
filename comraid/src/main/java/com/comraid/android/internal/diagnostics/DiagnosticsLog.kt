package com.comraid.android.internal.diagnostics

import android.util.Log
import com.comraid.android.ComRaidFailureEvent
import com.comraid.android.ComRaidListenerToken
import com.comraid.android.ComRaidLogLevel
import com.comraid.android.listeners.ComRaidFailureListener
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** logcat output. Callers pass only operation / error class / status; never secrets. */
internal object DiagnosticsLog {
  @Volatile var level: ComRaidLogLevel = ComRaidLogLevel.WARN
  private const val TAG = "ComRaid"

  fun log(at: ComRaidLogLevel, message: String) {
    try {
      if (at.severity == 0 || at.severity > level.severity) return
      when (at) {
        ComRaidLogLevel.ERROR -> Log.e(TAG, message)
        ComRaidLogLevel.WARN -> Log.w(TAG, message)
        ComRaidLogLevel.INFO -> Log.i(TAG, message)
        else -> Log.d(TAG, message)
      }
    } catch (_: Throwable) {
      // Never throw into the host (also covers unmocked android.util.Log in JVM tests).
    }
  }

  fun debug(message: String) = log(ComRaidLogLevel.DEBUG, message)
  fun warn(message: String) = log(ComRaidLogLevel.WARN, message)
}

/** Process-wide failure listener registry (local, independent of consent / reporting). */
internal object DiagnosticsListeners {
  private class Entry(val token: ComRaidListenerToken, val listener: ComRaidFailureListener)

  private val entries = CopyOnWriteArrayList<Entry>()

  /** Listener delivery thread; replaced in tests for determinism. */
  @Volatile var executor: Executor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "comraid-diagnostics-listeners").apply { isDaemon = true }
  }

  fun add(listener: ComRaidFailureListener): ComRaidListenerToken {
    val token = ComRaidListenerToken.create()
    entries.add(Entry(token, listener))
    return token
  }

  fun remove(token: ComRaidListenerToken) {
    entries.removeAll { it.token === token }
  }

  fun clear() = entries.clear()

  /** Off the caller's thread; a throwing or slow listener cannot affect others or the host. */
  fun dispatch(event: ComRaidFailureEvent) {
    if (entries.isEmpty()) return
    try {
      executor.execute {
        for (entry in entries) {
          try {
            entry.listener.onFailure(event)
          } catch (_: Throwable) {
            // swallowed by contract
          }
        }
      }
    } catch (_: Throwable) {
    }
  }
}
