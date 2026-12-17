package com.comraid.android.internal

import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The channel Android ends up with for a Category: sound, lock-screen visibility and badge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CategoryChannelTest {
  private val app get() = RuntimeEnvironment.getApplication()
  private val manager get() = app.getSystemService(NotificationManager::class.java)

  private fun category(
    id: String,
    sound: String? = null,
    visibility: String = "default",
    badge: Boolean = true
  ) = MobileApiClient.NotificationCategory(
    slug = id,
    name = id,
    androidChannelId = id,
    androidImportance = "high",
    androidSound = sound,
    androidLights = false,
    androidVibration = true,
    isDefault = false,
    androidLockscreenVisibility = visibility,
    androidBadge = badge
  )

  @Test
  fun sound_off_creates_a_channel_with_no_sound() {
    NotificationChannels.ensureCategories(app, listOf(category("quiet", sound = "off")))
    assertNull(manager.getNotificationChannel("quiet").sound)
  }

  @Test
  fun default_sound_keeps_the_system_sound() {
    NotificationChannels.ensureCategories(app, listOf(category("loud")))
    assertNotNull(manager.getNotificationChannel("loud").sound)
  }

  @Test
  fun unknown_custom_sound_falls_back_to_the_default_sound() {
    NotificationChannels.ensureCategories(app, listOf(category("typo", sound = "no_such_sound")))
    assertNotNull(manager.getNotificationChannel("typo").sound)
  }

  @Test
  fun lockscreen_visibility_is_applied_when_not_default() {
    mapOf(
      "public" to Notification.VISIBILITY_PUBLIC,
      "private" to Notification.VISIBILITY_PRIVATE,
      "secret" to Notification.VISIBILITY_SECRET
    ).forEach { (value, expected) ->
      NotificationChannels.ensureCategories(app, listOf(category("vis_$value", visibility = value)))
      assertEquals(value, expected, manager.getNotificationChannel("vis_$value").lockscreenVisibility)
    }
  }

  @Test
  fun default_visibility_leaves_the_phone_setting() {
    NotificationChannels.ensureCategories(app, listOf(category("plain")))
    assertEquals(VISIBILITY_NO_OVERRIDE, manager.getNotificationChannel("plain").lockscreenVisibility)
  }

  @Test
  fun badge_can_be_turned_off_and_is_on_by_default() {
    NotificationChannels.ensureCategories(
      app,
      listOf(category("nobadge", badge = false), category("badge"))
    )
    assertFalse(manager.getNotificationChannel("nobadge").canShowBadge())
    assertTrue(manager.getNotificationChannel("badge").canShowBadge())
  }

  private companion object {
    /** What a channel reports when nobody set a visibility (`NotificationManager.VISIBILITY_NO_OVERRIDE`). */
    const val VISIBILITY_NO_OVERRIDE = -1000
  }
}
