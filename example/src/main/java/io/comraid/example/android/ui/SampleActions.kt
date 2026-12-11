package io.comraid.example.android.ui

import io.comraid.example.android.EventLog

/** Runs SDK calls for the screen and writes what happened to the event log. */
class SampleActions(private val isConfigured: () -> Boolean, val onChanged: () -> Unit, private val background: (() -> Unit) -> Unit) {
  /** For calls that are safe on the main thread. */
  fun run(name: String, call: () -> Unit) {
    if (!ready()) return
    runCatching(call).onFailure { EventLog.add("$name failed: ${it.message}") }
    onChanged()
  }

  /** For calls that use the network and so must not run on the main thread. */
  fun network(name: String, onSuccess: () -> Unit = {}, call: () -> Unit) {
    if (!ready()) return
    EventLog.add("$name: started")
    background {
      runCatching(call)
        .onSuccess {
          onSuccess()
          EventLog.add("$name: ok")
        }
        .onFailure { EventLog.add("$name failed: ${it.message}") }
      onChanged()
    }
  }

  private fun ready(): Boolean {
    if (!isConfigured()) EventLog.add("Set comraid.appId in example/comraid.properties and rebuild")
    return isConfigured()
  }
}
