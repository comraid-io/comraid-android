package com.comraid.android.internal

import org.junit.Assert.assertEquals
import org.junit.Test

/** Seam: Android OS permission → `authorization_status` strings shared with iOS. */
class NotificationPermissionTest {
  @Test
  fun granted_and_enabled_is_authorized() {
    assertEquals(
      "authorized",
      NotificationPermission.from(
        apiLevel = 33,
        postNotificationsGranted = true,
        notificationsEnabled = true,
        hasRequestedPermission = true
      )
    )
  }

  @Test
  fun never_requested_on_android_13_is_notDetermined() {
    assertEquals(
      "notDetermined",
      NotificationPermission.from(
        apiLevel = 33,
        postNotificationsGranted = false,
        notificationsEnabled = false,
        hasRequestedPermission = false
      )
    )
  }

  @Test
  fun denied_after_prompt_is_denied() {
    assertEquals(
      "denied",
      NotificationPermission.from(
        apiLevel = 33,
        postNotificationsGranted = false,
        notificationsEnabled = false,
        hasRequestedPermission = true
      )
    )
  }

  @Test
  fun settings_disabled_after_grant_is_denied() {
    assertEquals(
      "denied",
      NotificationPermission.from(
        apiLevel = 33,
        postNotificationsGranted = true,
        notificationsEnabled = false,
        hasRequestedPermission = true
      )
    )
  }
}
