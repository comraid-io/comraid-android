@file:Suppress("unused") // public API: called by host apps

package com.comraid.android

/**
 * RNFirebase-shaped remote Notification event payload.
 * [data] holds sender keys only (ComRaid `cr_*` reserved keys stripped).
 * [attributionToken] is first-class so JS / presentNotification can ACK opened.
 * Presentation fields ([imageUrl], [subtitle], [sound], [badge], [threadId],
 * [androidChannelId], [priority]) are first-class so presentNotification keeps them.
 * [subtitle] is exposed for parity; Android trays never draw it.
 * [priority] is always `"high"` or `"normal"` on received events (default `"high"`).
 */
public data class RemoteMessageEvent(
  val messageId: String?,
  val deliveryId: String?,
  val attributionToken: String? = null,
  val title: String?,
  val body: String?,
  val data: Map<String, String>,
  val deepLink: String?,
  val actions: List<RemoteMessageAction>,
  val actionId: String? = null,
  val imageUrl: String? = null,
  val subtitle: String? = null,
  val sound: String? = null,
  val badge: Int? = null,
  val threadId: String? = null,
  val androidChannelId: String? = null,
  val priority: String = "high",
  /** End of a Countdown Notification, Unix epoch milliseconds. Null when there is no countdown. */
  val countdownEndsAt: Long? = null,
  /** When a Pinned Notification stops being pinned, Unix epoch milliseconds. Null when not pinned. */
  val pinnedUntil: Long? = null
)

public data class RemoteMessageAction(val id: String, val text: String, val icon: String? = null)
