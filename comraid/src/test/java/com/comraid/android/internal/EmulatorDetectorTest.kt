package com.comraid.android.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmulatorDetectorTest {
  private fun info(
    fingerprint: String = "google/husky/husky:14/AP1A.240405.002/11480754:user/release-keys",
    hardware: String = "husky",
    model: String = "Pixel 8 Pro",
    manufacturer: String = "Google",
    brand: String = "google",
    product: String = "husky",
    device: String = "husky"
  ) = BuildInfo(fingerprint, hardware, model, manufacturer, brand, product, device)

  @Test fun pixelIsNotAnEmulator() {
    assertFalse(EmulatorDetector.isEmulator(info()))
  }

  @Test fun samsungIsNotAnEmulator() {
    val samsung = info(
      fingerprint = "samsung/o1sxeea/o1s:14/UP1A.231005.007/G998BXXUGHXK1:user/release-keys",
      hardware = "exynos2100",
      model = "SM-G998B",
      manufacturer = "samsung",
      brand = "samsung",
      product = "o1sxeea",
      device = "o1s"
    )
    assertFalse(EmulatorDetector.isEmulator(samsung))
  }

  @Test fun samsungKnoxMarkerIsNotNox() {
    assertFalse(EmulatorDetector.isEmulator(info(model = "SM-G998B Knox", brand = "samsung_knox")))
  }

  @Test fun xiaomiIsNotAnEmulator() {
    val xiaomi = info(
      fingerprint = "Xiaomi/cupid_global/cupid:14/UKQ1.230804.001:user/release-keys",
      hardware = "qcom",
      model = "2201123G",
      manufacturer = "Xiaomi",
      brand = "Xiaomi",
      product = "cupid_global",
      device = "cupid"
    )
    assertFalse(EmulatorDetector.isEmulator(xiaomi))
  }

  @Test fun nullValuesAreNotAnEmulator() {
    assertFalse(EmulatorDetector.isEmulator(BuildInfo(null, null, null, null, null, null, null)))
  }

  @Test fun androidStudioEmulatorImages() {
    assertTrue(EmulatorDetector.isEmulator(info(fingerprint = "generic_x86_64/sdk_x86_64/generic:9/PSR1/1:userdebug/test-keys")))
    assertTrue(EmulatorDetector.isEmulator(info(fingerprint = "google/sdk_gphone64_arm64/emu64a:14/UE1A/1:userdebug/dev-keys")))
    assertTrue(EmulatorDetector.isEmulator(info(fingerprint = "foo/bar/emulator64:14/X/1:user/keys")))
    assertTrue(EmulatorDetector.isEmulator(info(hardware = "goldfish")))
    assertTrue(EmulatorDetector.isEmulator(info(hardware = "ranchu")))
    assertTrue(EmulatorDetector.isEmulator(info(model = "Android Emulator")))
    assertTrue(EmulatorDetector.isEmulator(info(model = "Android SDK built for x86")))
    assertTrue(EmulatorDetector.isEmulator(info(product = "sdk_gphone64_arm64")))
    assertTrue(EmulatorDetector.isEmulator(info(product = "google_sdk")))
    assertTrue(EmulatorDetector.isEmulator(info(product = "emulator_x86")))
    assertTrue(EmulatorDetector.isEmulator(info(manufacturer = "Genymotion")))
  }

  @Test fun desktopEmulatorMarkersAreMatchedCaseInsensitively() {
    assertTrue(EmulatorDetector.isEmulator(info(manufacturer = "BlueStacks")))
    assertTrue(EmulatorDetector.isEmulator(info(brand = "Nox")))
    assertTrue(EmulatorDetector.isEmulator(info(model = "LDPlayer 9")))
    assertTrue(EmulatorDetector.isEmulator(info(hardware = "vbox86")))
    assertTrue(EmulatorDetector.isEmulator(info(product = "MEmu")))
    assertEquals(false, EmulatorDetector.isEmulator(info(model = "Pixel 8")))
  }
}
