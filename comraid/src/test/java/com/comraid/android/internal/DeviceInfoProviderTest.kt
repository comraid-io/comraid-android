package com.comraid.android.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DeviceInfoProviderTest {
  private fun collectWith(fingerprint: String, hardware: String, model: String) {
    ReflectionHelpers.setStaticField(android.os.Build::class.java, "FINGERPRINT", fingerprint)
    ReflectionHelpers.setStaticField(android.os.Build::class.java, "HARDWARE", hardware)
    ReflectionHelpers.setStaticField(android.os.Build::class.java, "MODEL", model)
  }

  private fun extras() = AndroidDeviceInfoProvider(RuntimeEnvironment.getApplication()).collect().extras

  @Test fun emulatorIsMarked() {
    collectWith("generic/sdk/x", "ranchu", "Android SDK built for x86")
    assertEquals(mapOf<String, Any?>("is_emulator" to true), extras())
  }

  @Test fun realDeviceNeverCarriesTheKey() {
    collectWith("google/husky/husky:14/AP1A:user/release-keys", "husky", "Pixel 8 Pro")
    assertTrue(extras().isEmpty())
  }
}
