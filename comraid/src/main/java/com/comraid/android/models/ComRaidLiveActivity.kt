@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.models

/** A Live activity that is showing on this device as an ongoing live update. */
public data class ComRaidLiveActivity(
  /** Your own activity id, the same one used in the ComRaid API. */
  val id: String,

  /** The activity type given when it was started, for example `delivery`. */
  val type: String
)
