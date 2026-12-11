@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.listeners

import com.comraid.android.models.InAppButton
import com.comraid.android.models.InAppMessage

/**
 * Observes the life of In-app messages (display and dismissal) and button taps. It cannot
 * change or suppress a message. Every method has a no-op default.
 */
public interface InAppMessageListener {
  public fun willDisplay(message: InAppMessage): Unit = Unit

  public fun didDisplay(message: InAppMessage): Unit = Unit

  public fun willDismiss(message: InAppMessage): Unit = Unit

  public fun didDismiss(message: InAppMessage): Unit = Unit

  /** A button was tapped. Route [InAppButton.deepLink] yourself: the SDK never opens it. */
  public fun didClick(message: InAppMessage, button: InAppButton): Unit = Unit
}

/**
 * Reports what happened to one In-app message. A [InAppMessagePresenter] calls these as the
 * user sees, taps or dismisses its own UI; the default layouts call them for you.
 * Calling them for a Test send is safe: no ACK is sent.
 */
public interface InAppMessageHandle {
  /** The message is on screen. Records an impression once. */
  public fun impression()

  /** The user tapped the button with [buttonId]. Unknown ids are ignored. */
  public fun clicked(buttonId: String)

  /** The user closed the message without (or after) tapping a button. Records a dismissal once. */
  public fun dismissed()
}

/**
 * Draws In-app messages in place of the SDK's default layouts. Register one with
 * `ComRaid.setInAppMessagePresenter`; the SDK then draws nothing itself, and you report
 * what happened through `handle`. `triggers` are the values set with `ComRaid.addTrigger`.
 */
public fun interface InAppMessagePresenter {
  public fun present(message: InAppMessage, handle: InAppMessageHandle, triggers: Map<String, String>)
}
