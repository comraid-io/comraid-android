@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

import com.comraid.android.listeners.InAppMessagePresenter

/** How an In-app message is laid out. The SDK draws these natively; a [InAppMessagePresenter] can draw its own. */
public enum class InAppLayout(public val wire: String) {
  MODAL("modal"),
  BANNER_TOP("banner_top"),
  BANNER_BOTTOM("banner_bottom"),
  FULLSCREEN("fullscreen")
  ;

  public companion object {
    public fun fromWire(value: String?): InAppLayout? = entries.firstOrNull { it.wire == value }
  }
}

/** A button on an In-app message. The host app routes [deepLink]; the SDK never opens it. */
public data class InAppButton(val id: String, val label: String, val deepLink: String? = null)

/** One In-app message as received from ComRaid. */
public data class InAppMessage(
  val id: String,
  val layout: InAppLayout,
  val title: String,
  val body: String,
  val imageUrl: String? = null,
  val buttons: List<InAppButton> = emptyList(),
  /** Start of the display window in epoch milliseconds; null means no start. */
  val startAtMillis: Long? = null,
  /** End of the display window in epoch milliseconds; null means no end. */
  val endAtMillis: Long? = null,
  /** True for a Dashboard Test send: shown normally, but the SDK makes no ACKs for it. */
  val isTest: Boolean = false
)
