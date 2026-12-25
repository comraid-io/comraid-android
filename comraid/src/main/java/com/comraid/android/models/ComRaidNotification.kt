@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

public data class ComRaidNotification(
  val id: String,
  val title: String,
  val body: String,
  val channelId: String? = null,
  val data: Map<String, String> = emptyMap(),

  val pinned: Boolean = false,

  /** How long a [pinned] notification stays once shown. Default 8 hours, at most 24 hours. */
  val pinnedDurationMillis: Long = DEFAULT_PINNED_DURATION_MILLIS,

  /** Up to 3 action buttons. Invalid lists are rejected when the notification is presented or scheduled. */
  val actions: List<ComRaidNotificationAction> = emptyList(),

  /** Sound name (`res/raw`). Null uses the SDK default. On Android 8+ the channel sound still applies. */
  val sound: String? = null
) {
  public companion object {
    public const val DEFAULT_PINNED_DURATION_MILLIS: Long = 8 * 60 * 60 * 1000L
    public const val MAX_PINNED_DURATION_MILLIS: Long = 24 * 60 * 60 * 1000L
  }
}
