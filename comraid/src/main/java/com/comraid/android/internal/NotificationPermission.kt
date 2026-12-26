package com.comraid.android.internal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit

/** OS notification permission reported on mobile register / session / token sync. */
internal data class NotificationPermissionState(
  val authorizationStatus: String,
  val notificationsEnabled: Boolean
)

/**
 * Maps Android notification permission to the same `authorization_status` strings
 * as iOS (`authorized` / `denied` / `notDetermined`).
 */
internal object NotificationPermission {
  const val AUTHORIZED = "authorized"
  const val DENIED = "denied"
  const val NOT_DETERMINED = "notDetermined"

  fun from(
    apiLevel: Int,
    postNotificationsGranted: Boolean,
    notificationsEnabled: Boolean,
    hasRequestedPermission: Boolean
  ): String {
    if (postNotificationsGranted && notificationsEnabled) {
      return AUTHORIZED
    }
    if (
      apiLevel >= Build.VERSION_CODES.TIRAMISU &&
      !postNotificationsGranted &&
      !hasRequestedPermission
    ) {
      return NOT_DETERMINED
    }
    return DENIED
  }

  fun read(context: Context): NotificationPermissionState {
    val app = context.applicationContext
    val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
      PackageManager.PERMISSION_GRANTED
    val enabled = granted && NotificationManagerCompat.from(app).areNotificationsEnabled()
    return NotificationPermissionState(
      authorizationStatus = from(
        apiLevel = Build.VERSION.SDK_INT,
        postNotificationsGranted = granted,
        notificationsEnabled = enabled,
        hasRequestedPermission = PermissionSyncStore(app).hasRequestedPermission()
      ),
      notificationsEnabled = enabled
    )
  }
}

/** Last reported permission and whether this install has shown the OS prompt. */
internal class PermissionSyncStore(context: Context) {
  private val preferences =
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun hasRequestedPermission(): Boolean = preferences.getBoolean(KEY_REQUESTED, false)

  fun markPermissionRequested() {
    preferences.edit(commit = true) { putBoolean(KEY_REQUESTED, true) }
  }

  fun lastSynced(): NotificationPermissionState? {
    val status = preferences.getString(KEY_STATUS, null) ?: return null
    if (!preferences.contains(KEY_ENABLED)) return null
    return NotificationPermissionState(status, preferences.getBoolean(KEY_ENABLED, false))
  }

  fun rememberSynced(state: NotificationPermissionState) {
    preferences.edit(commit = true) {
      putString(KEY_STATUS, state.authorizationStatus)
      putBoolean(KEY_ENABLED, state.notificationsEnabled)
    }
  }

  fun clear() {
    preferences.edit(commit = true) { clear() }
  }

  internal companion object {
    const val PREFS = "comraid_notification_permission"
    const val KEY_REQUESTED = "requested"
    const val KEY_STATUS = "authorization_status"
    const val KEY_ENABLED = "notifications_enabled"
  }
}
