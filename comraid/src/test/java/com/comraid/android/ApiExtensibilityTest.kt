package com.comraid.android

import com.comraid.android.models.ComRaidException
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiExtensibilityTest {
  @Test
  fun exception_is_not_sealed_so_host_when_needs_else() {
    assertFalse(ComRaidException::class.java.isSealed)
    assertTrue(Modifier.isAbstract(ComRaidException::class.java.modifiers))
    val e: ComRaidException = ComRaidException.NotConfigured()
    val label = when (e) {
      is ComRaidException.NotConfigured -> "nc"
      else -> "other"
    }
    assertEquals("nc", label)
  }

  @Test
  fun configuration_has_no_copy_or_component_functions() {
    val names = ComRaidConfiguration::class.java.methods.map { it.name }
    assertFalse(names.any { it == "copy" || it.startsWith("component") })
  }

  @Test
  fun configuration_builder_matches_constructor_defaults() {
    val built = ComRaidConfiguration.Builder("cr_app_x", 7).build()
    assertEquals(ComRaidConfiguration(appId = "cr_app_x", smallIconResourceId = 7), built)
    assertEquals(ComRaidConfiguration(appId = "cr_app_x", smallIconResourceId = 7).hashCode(), built.hashCode())
  }

  @Test
  fun builder_and_toBuilder_roundtrip() {
    val base = ComRaidConfiguration.Builder("cr_app_x", 7)
      .apiBaseUrl("https://x.test")
      .displayForegroundNotifications(false)
      .accentColor(0xFF112233.toInt())
      .build()
    assertEquals("https://x.test", base.apiBaseUrl)
    assertEquals(false, base.displayForegroundNotifications)
    val changed = base.toBuilder().defaultChannelName("Alerts").build()
    assertEquals("Alerts", changed.defaultChannelName)
    assertEquals(base.apiBaseUrl, changed.apiBaseUrl)
    assertEquals(base.accentColor, changed.accentColor)
  }
}
