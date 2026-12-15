package com.comraid.android.internal

import android.os.Build

/** The [Build] values the emulator check looks at. */
internal data class BuildInfo(
  val fingerprint: String?,
  val hardware: String?,
  val model: String?,
  val manufacturer: String?,
  val brand: String?,
  val product: String?,
  val device: String?
) {
  companion object {
    fun current(): BuildInfo = BuildInfo(
      fingerprint = Build.FINGERPRINT,
      hardware = Build.HARDWARE,
      model = Build.MODEL,
      manufacturer = Build.MANUFACTURER,
      brand = Build.BRAND,
      product = Build.PRODUCT,
      device = Build.DEVICE
    )
  }
}

/** Tells whether this process runs on an emulator, so the Dashboard can mark such devices. */
internal object EmulatorDetector {
  fun isEmulator(): Boolean = isEmulator(BuildInfo.current())

  fun isEmulator(info: BuildInfo): Boolean = isAndroidStudioEmulator(info) || isDesktopEmulator(info)

  private fun isAndroidStudioEmulator(info: BuildInfo): Boolean {
    val fingerprint = info.fingerprint.orEmpty().lowercase()
    val hardware = info.hardware.orEmpty().lowercase()
    val model = info.model.orEmpty()
    val product = info.product.orEmpty().lowercase()
    return fingerprint.startsWith("generic") ||
      fingerprint.contains("emulator") ||
      fingerprint.contains("sdk_gphone") ||
      hardware == "goldfish" ||
      hardware == "ranchu" ||
      model.contains("Emulator", ignoreCase = true) ||
      model.contains("Android SDK built for", ignoreCase = true) ||
      product.startsWith("sdk") ||
      product.startsWith("google_sdk") ||
      product.startsWith("emulator") ||
      info.manufacturer.orEmpty().contains("Genymotion", ignoreCase = true)
  }

  /**
   * Best effort and unverified: the BlueStacks, Nox, LDPlayer, MEmu and VirtualBox markers are
   * commonly reported values, not checked against real installs. A miss only means the device is
   * not marked. "nox" must stand alone so Samsung's "Knox" never matches.
   */
  private fun isDesktopEmulator(info: BuildInfo): Boolean {
    val fields = listOf(info.manufacturer, info.brand, info.model, info.product, info.hardware)
      .map { it.orEmpty().lowercase() }
    return fields.any { field ->
      DESKTOP_MARKERS.any { field.contains(it) } || NOX.containsMatchIn(field)
    }
  }

  private val DESKTOP_MARKERS = listOf("bluestacks", "ldplayer", "vbox", "memu")
  private val NOX = Regex("(^|[^a-z])nox([^a-z]|$)")
}
