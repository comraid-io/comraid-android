package com.comraid.android.internal

import com.comraid.android.models.ComRaidException
import com.google.firebase.messaging.FirebaseMessaging
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads the FCM registration token via Firebase Messaging.
 * The host app must put Firebase Messaging on the classpath.
 */
internal class FcmTokenProvider : TokenProvider {
  @Suppress("DEPRECATION") // FCM token API, deprecated in firebase-messaging 26
  override fun currentToken(): String {
    val latch = CountDownLatch(1)
    var token: String? = null
    var error: Exception? = null
    FirebaseMessaging.getInstance().token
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
}
