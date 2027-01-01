package com.comraid.android.internal

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import java.util.concurrent.atomic.AtomicBoolean

/** Watches the host's Activities. Registers once per process, however often it is asked to. */
internal class ProcessLifecycle(
  private val onForeground: () -> Unit,
  private val onBackground: () -> Unit,
  private val onResumed: (Activity) -> Unit,
  private val onPaused: (Activity) -> Unit
) {
  private val registered = AtomicBoolean(false)

  @Volatile private var tracker: ForegroundCounter? = null

  /** True when an Activity was on screen at the last lifecycle event seen since [register]. */
  val isForeground: Boolean get() = tracker?.isForeground == true

  fun register(appContext: Context) {
    if (!registered.compareAndSet(false, true)) return
    val application = appContext as? Application ?: return
    val tracker = ForegroundCounter(onForeground, onBackground).also { tracker = it }
    application.registerActivityLifecycleCallbacks(
      object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) = tracker.started()

        override fun onActivityStopped(activity: Activity) = tracker.stopped()

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

        override fun onActivityResumed(activity: Activity) {
          // An Activity already started before configure() was never counted: resumed means foreground.
          tracker.resumed()
          onResumed(activity)
        }

        override fun onActivityPaused(activity: Activity) = onPaused(activity)

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
      }
    )
  }

  fun reset() {
    registered.set(false)
    tracker = null
  }
}
