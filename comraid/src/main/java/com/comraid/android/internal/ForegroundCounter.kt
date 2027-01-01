package com.comraid.android.internal

/**
 * Counts started Activities, clamped at 0. When the SDK was configured after the first Activity
 * started, that Activity was never counted; [resumed] recovers it so the foreground event is not lost.
 */
internal class ForegroundCounter(private val onForeground: () -> Unit, private val onBackground: () -> Unit) {
  private var count = 0

  val isForeground: Boolean
    @Synchronized get() = count > 0

  @Synchronized
  fun started() {
    if (count++ == 0) onForeground()
  }

  @Synchronized
  fun stopped() {
    if (count == 0) return
    if (--count == 0) onBackground()
  }

  @Synchronized
  fun resumed() {
    if (count == 0) {
      count = 1
      onForeground()
    }
  }
}
