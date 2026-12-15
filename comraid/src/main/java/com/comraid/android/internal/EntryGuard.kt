package com.comraid.android.internal

import android.content.Context
import com.comraid.android.internal.diagnostics.CrashSafety
import com.comraid.android.internal.diagnostics.Diag

/**
 * Every place the system calls into the SDK (a push arrives, the phone restarts, an alarm fires, a
 * notification is tapped) runs through here. An unexpected error is reported as a diagnostics event
 * and swallowed: a bug in ComRaid, or an unusual phone, may cost one notification, but it must never
 * take down the host app.
 *
 * Out-of-memory and stack-overflow errors are not swallowed. They mean the process is in trouble, and
 * hiding them would only move the failure somewhere harder to find.
 */
internal object EntryGuard {
  inline fun run(context: Context?, entry: String, block: () -> Unit) {
    try {
      if (context != null) CrashSafety.start(context)
      block()
    } catch (e: VirtualMachineError) {
      throw e
    } catch (t: Throwable) {
      report(context, entry, t)
    }
  }

  fun report(context: Context?, entry: String, t: Throwable) {
    try {
      Diag.forContext(context).throwable(entry, t)
    } catch (_: Throwable) {
    }
  }
}
