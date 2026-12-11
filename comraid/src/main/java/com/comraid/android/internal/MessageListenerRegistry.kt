package com.comraid.android.internal

import com.comraid.android.RemoteMessageEvent
import com.comraid.android.listeners.RemoteMessageListener
import com.comraid.android.listeners.TokenRefreshListener
import java.util.concurrent.CopyOnWriteArrayList

/** The host's message and token listeners, and the tap that started the app. */
internal class MessageListenerRegistry {
  val foreground = CopyOnWriteArrayList<RemoteMessageListener>()
  val background = CopyOnWriteArrayList<RemoteMessageListener>()
  val opened = CopyOnWriteArrayList<RemoteMessageListener>()
  val tokenRefresh = CopyOnWriteArrayList<TokenRefreshListener>()

  private val lock = Any()
  private var initial: RemoteMessageEvent? = null
  private var initialConsumed = false

  /** Returns the stored opening tap once, then null. */
  fun takeInitialNotification(): RemoteMessageEvent? = synchronized(lock) {
    if (initialConsumed) return null
    val value = initial ?: return null
    initialConsumed = true
    initial = null
    value
  }

  /** Tells the opened listeners. The event is also kept on a cold start, or when nothing listens yet. */
  fun deliverOpened(event: RemoteMessageEvent, coldStart: Boolean) {
    synchronized(lock) {
      if (!initialConsumed && initial == null && (coldStart || opened.isEmpty())) initial = event
    }
    opened.forEach { runCatching { it.onRemoteMessage(event) } }
  }

  fun deliverReceived(event: RemoteMessageEvent, appInForeground: Boolean) {
    val targets = if (appInForeground) foreground else background
    targets.forEach { runCatching { it.onRemoteMessage(event) } }
  }

  fun deliverToken(token: String) {
    if (token.isBlank()) return
    tokenRefresh.forEach { runCatching { it.onTokenRefresh(token) } }
  }

  fun clear() {
    foreground.clear()
    background.clear()
    opened.clear()
    tokenRefresh.clear()
    synchronized(lock) {
      initial = null
      initialConsumed = false
    }
  }
}
