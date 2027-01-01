package com.comraid.android.internal

import android.app.NotificationChannel
import android.app.NotificationManager
import com.comraid.android.ComRaidConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The default channel (`comraid.general`) is heads-up unless the host app says otherwise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DefaultChannelTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val manager get() = app.getSystemService(NotificationManager::class.java)

  private fun configuration(importance: String? = null, sound: String? = null): ComRaidConfiguration {
    val builder = ComRaidConfiguration.Builder("cr_app_test", 1)
    importance?.let { builder.defaultChannelImportance(it) }
    sound?.let { builder.defaultChannelSound(it) }
    return builder.build()
  }

  @Test
  fun no_config_creates_the_channel_at_high_importance() {
    NotificationChannels.ensureDefault(app, configuration())
    val channel = manager.getNotificationChannel("comraid.general")
    assertNotNull(channel)
    assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
    assertEquals("General", channel.name.toString())
  }

  @Test
  fun configured_importance_is_respected() {
    mapOf(
      "min" to NotificationManager.IMPORTANCE_MIN,
      "low" to NotificationManager.IMPORTANCE_LOW,
      "default" to NotificationManager.IMPORTANCE_DEFAULT,
      "high" to NotificationManager.IMPORTANCE_HIGH
    ).forEach { (value, expected) ->
      val id = "ch.$value"
      val config = configuration(importance = value).toBuilder().defaultChannelId(id).build()
      NotificationChannels.ensureDefault(app, config)
      assertEquals(value, expected, manager.getNotificationChannel(id).importance)
    }
  }

  @Test
  fun unknown_importance_falls_back_to_high() {
    NotificationChannels.ensureDefault(app, configuration(importance = "loud"))
    assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel("comraid.general").importance)
  }

  @Test
  fun sound_none_creates_a_silent_channel() {
    NotificationChannels.ensureDefault(app, configuration(sound = "none"))
    assertNull(manager.getNotificationChannel("comraid.general").sound)
  }

  @Test
  fun sound_default_keeps_the_system_notification_sound() {
    NotificationChannels.ensureDefault(app, configuration(sound = "default"))
    assertNotNull(manager.getNotificationChannel("comraid.general").sound)
  }

  /** A channel keeps its first sound, but an app update can renumber resource ids. */
  @Test
  fun raw_sound_is_saved_by_name_not_by_resource_id() {
    NotificationChannels.ensureDefault(app, configuration(sound = "chime.wav"))
    assertEquals(
      "android.resource://${app.packageName}/raw/chime",
      manager.getNotificationChannel("comraid.general").sound.toString()
    )
  }

  @Test
  fun missing_raw_sound_keeps_the_system_notification_sound() {
    NotificationChannels.ensureDefault(app, configuration(sound = "no_such_sound"))
    assertNotNull(manager.getNotificationChannel("comraid.general").sound)
  }

  @Test
  fun existing_channel_is_not_recreated_or_changed() {
    manager.createNotificationChannel(
      NotificationChannel("comraid.general", "Old name", NotificationManager.IMPORTANCE_LOW)
    )
    NotificationChannels.ensureDefault(app, configuration(importance = "high", sound = "none"))
    val channel = manager.getNotificationChannel("comraid.general")
    assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    assertEquals("Old name", channel.name.toString())
    assertNotNull(channel.sound)
  }

  @Test
  fun builder_defaults_are_high_and_default_sound() {
    val built = configuration()
    assertEquals("high", built.defaultChannelImportance)
    assertEquals("default", built.defaultChannelSound)
    val changed = built.toBuilder().defaultChannelImportance("low").defaultChannelSound("none").build()
    assertEquals("low", changed.defaultChannelImportance)
    assertEquals("none", changed.defaultChannelSound)
  }

  @Test
  fun saved_configuration_keeps_importance_and_sound() {
    val store = SdkConfigStore(app)
    store.save(configuration(importance = "low", sound = "chime"))
    val loaded = store.load()!!
    assertEquals("low", loaded.defaultChannelImportance)
    assertEquals("chime", loaded.defaultChannelSound)
  }
}
