package io.comraid.example.android

import com.comraid.android.ComRaid
import com.comraid.android.RemoteMessageEvent
import com.comraid.android.listeners.RemoteMessageListener
import com.comraid.android.models.ComRaidNotification

/** What the example does with a push that arrives while the app is open. */
enum class ForegroundChoice(val label: String) {
  NO_HANDLER("No handler"),
  SHOW("Show it"),
  POPUP("Own popup"),
  LOCAL("Local notification"),
  IGNORE("Ignore")
}

/**
 * Adding a foreground listener means the app decides what to show, so "No handler" adds none.
 * [showPopup] draws the app's own UI.
 */
class ForegroundHandler(private val showPopup: (RemoteMessageEvent) -> Unit) {
  private var listener: RemoteMessageListener? = null

  fun apply(choice: ForegroundChoice) {
    listener?.let { ComRaid.removeForegroundMessageListener(it) }
    listener = if (choice == ForegroundChoice.NO_HANDLER) null else RemoteMessageListener { handle(choice, it) }
    listener?.let { ComRaid.addForegroundMessageListener(it) }
  }

  private fun handle(choice: ForegroundChoice, event: RemoteMessageEvent) {
    EventLog.add("received (foreground): title=${event.title} data=${event.data}")
    when (choice) {
      ForegroundChoice.SHOW -> ComRaid.presentNotification(event)

      ForegroundChoice.POPUP -> showPopup(event)

      ForegroundChoice.LOCAL -> ComRaid.presentLocalNotification(
        ComRaidNotification(id = "example-from-push", title = event.title ?: "New message", body = event.body ?: "Open the app")
      )

      ForegroundChoice.NO_HANDLER, ForegroundChoice.IGNORE -> Unit
    }
  }
}
