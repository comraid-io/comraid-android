package com.comraid.android.internal

import android.app.Activity
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.listeners.InAppMessageListener
import com.comraid.android.listeners.InAppMessagePresenter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-app registrations live here, not on the manager, so they apply even when the host registers a
 * presenter, listener or trigger before configure(), and survive re-configuring.
 *
 * @param current the manager of the configured SDK, or null before configure().
 */
internal class InAppRegistrations(private val current: () -> InAppMessageManager?) {
  @Volatile private var presenter: InAppMessagePresenter? = null

  @Volatile private var paused = false
  private val listeners = CopyOnWriteArrayList<InAppMessageListener>()
  private val triggers = ConcurrentHashMap<String, String>()
  private val activityTracker = InAppActivityTracker()

  fun setPresenter(value: InAppMessagePresenter?) {
    presenter = value
    current()?.presenter = value
  }

  fun addListener(listener: InAppMessageListener) {
    listeners.addIfAbsent(listener)
    current()?.addListener(listener)
  }

  fun removeListener(listener: InAppMessageListener) {
    listeners.remove(listener)
    current()?.removeListener(listener)
  }

  fun addTrigger(key: String, value: String) {
    triggers[key] = value
    current()?.addTrigger(key, value)
  }

  fun addTriggers(values: Map<String, String>) {
    triggers.putAll(values)
    current()?.addTriggers(values)
  }

  fun removeTrigger(key: String) {
    triggers.remove(key)
    current()?.removeTrigger(key)
  }

  fun clearTriggers() {
    triggers.clear()
    current()?.clearTriggers()
  }

  fun triggers(): Map<String, String> = triggers.toMap()

  fun setPaused(value: Boolean) {
    paused = value
    current()?.paused = value
  }

  fun isPaused(): Boolean = paused

  fun activityResumed(activity: Activity) {
    activityTracker.resumed(activity)
    current()?.onHostReady()
  }

  fun activityPaused(activity: Activity) {
    activityTracker.paused(activity)
  }

  /** Builds the manager and replays registrations made before (or independent of) configure. */
  fun buildManager(
    api: MobileApiClient,
    store: SubscriptionStore,
    ackQueue: AckQueue,
    blobStore: JsonBlobStore,
    clock: () -> Long,
    runInBackground: (() -> Unit) -> Unit,
    runOnMain: (() -> Unit) -> Unit,
    flush: () -> Unit,
    reporter: DiagnosticsReporter
  ): InAppMessageManager {
    val manager = InAppMessageManager(
      fetcher = {
        val id = store.subscriptionId
        val credential = store.credential
        if (id.isNullOrBlank() || credential.isNullOrBlank()) throw NoRegisteredSubscription()
        api.listInAppMessages(id, credential)
      },
      acks = AckQueueInAppSink(ackQueue, clock, flush),
      store = blobStore,
      clock = clock,
      runInBackground = runInBackground,
      runOnMain = runOnMain,
      display = DefaultInAppDisplay({ activityTracker.current() }),
      reporter = reporter
    )
    manager.presenter = presenter
    manager.paused = paused
    manager.addTriggers(triggers)
    listeners.forEach { manager.addListener(it) }
    return manager
  }

  fun clear() {
    presenter = null
    paused = false
    listeners.clear()
    triggers.clear()
  }
}
