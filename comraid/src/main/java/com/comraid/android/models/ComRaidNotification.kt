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
  val pinnedDurationMillis: Long = DEFAULT_PINNED_DURATION_MILLIS
) {
  public companion object {
    public const val DEFAULT_PINNED_DURATION_MILLIS: Long = 8 * 60 * 60 * 1000L
    public const val MAX_PINNED_DURATION_MILLIS: Long = 24 * 60 * 60 * 1000L
  }
}
