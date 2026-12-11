@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.listeners

import com.comraid.android.ComRaidFailureEvent

public fun interface ComRaidFailureListener {
  public fun onFailure(event: ComRaidFailureEvent)
}
