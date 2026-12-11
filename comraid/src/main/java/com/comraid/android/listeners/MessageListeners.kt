@file:Suppress("unused") // public API: called by host apps

package com.comraid.android.listeners

import com.comraid.android.RemoteMessageEvent

public fun interface RemoteMessageListener {
  public fun onRemoteMessage(event: RemoteMessageEvent)
}

public fun interface TokenRefreshListener {
  public fun onTokenRefresh(token: String)
}
