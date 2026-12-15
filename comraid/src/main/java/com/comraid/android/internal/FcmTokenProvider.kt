package com.comraid.android.internal

import com.comraid.android.models.ComRaidException
import com.google.android.gms.tasks.Task
import com.google.firebase.messaging.FirebaseMessaging
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads the FCM registration token via Firebase Messaging.
 * The host app must put Firebase Messaging on the classpath.
 */
internal class FcmTokenProvider(
  // Test seam. The default body only loads Firebase classes when it runs, inside the guard below.
  private val tokenTask: () -> Task<String> = {
    @Suppress("DEPRECATION")
    FirebaseMessaging.getInstance().token
  }
) : TokenProvider {
  @Suppress("DEPRECATION") // FCM token API, deprecated in firebase-messaging 26
  override fun currentToken(): String {
    val latch = CountDownLatch(1)
    var token: String? = null
    var error: Exception? = null
    val task = try {
      tokenTask()
    } catch (e: IllegalStateException) {
      // Firebase is not initialised, for example there is no google-services.json.
      throw unavailable()
    } catch (e: LinkageError) {
      // Includes NoClassDefFoundError when the host app has no firebase-messaging.
      throw unavailable()
    }
    task
      .addOnCompleteListener { task ->
        if (task.isSuccessful) {
          token = task.result
        } else {
          error = task.exception ?: IllegalStateException("FCM token request failed")
        }
        latch.countDown()
      }
    if (!latch.await(30, TimeUnit.SECONDS)) {
      throw ComRaidException.ApiError("Timed out waiting for FCM registration token", null, "timeout")
    }
    error?.let { throw ComRaidException.ApiError("Could not obtain FCM token: ${it.message}", null, "platform") }
    return token?.takeIf { it.isNotBlank() }
      ?: throw ComRaidException.ApiError("FCM registration token was empty", null, "platform")
  }

  private fun unavailable() = ComRaidException.ApiError(
    "Firebase Messaging is missing or not configured (no google-services.json?), " +
      "so push is unavailable on this device",
    null,
    "platform"
  )
}
