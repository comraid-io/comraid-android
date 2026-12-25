@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

/** Action button on a Local notification (`id`, `text`, optional host drawable `icon`). */
public data class ComRaidNotificationAction(
  val id: String,
  val text: String,
  val icon: String? = null
)
