package com.comraid.android.internal

import com.comraid.android.models.ComRaidException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FcmTokenProviderTest {
  private fun failure(throwable: Throwable): ComRaidException.ApiError {
    try {
      FcmTokenProvider { throw throwable }.currentToken()
    } catch (e: ComRaidException.ApiError) {
      return e
    }
    fail("expected ApiError")
    throw AssertionError()
  }

  @Test fun uninitialisedFirebaseBecomesPlatformError() {
    val error = failure(IllegalStateException("FirebaseApp is not initialized"))
    assertEquals("platform", error.errorClass)
    assertTrue(error.message!!.contains("Firebase Messaging is missing or not configured"))
    assertTrue(error.message!!.contains("push is unavailable on this device"))
  }

  @Test fun missingFirebaseClassesBecomePlatformError() {
    val error = failure(NoClassDefFoundError("com/google/firebase/messaging/FirebaseMessaging"))
    assertEquals("platform", error.errorClass)
    assertTrue(error.message!!.contains("push is unavailable"))
  }

  @Test fun otherLinkageErrorsBecomePlatformError() {
    assertEquals("platform", failure(UnsatisfiedLinkError("x")).errorClass)
  }

  @Test fun outOfMemoryIsNotSwallowed() {
    try {
      FcmTokenProvider { throw OutOfMemoryError() }.currentToken()
      fail("expected OutOfMemoryError")
    } catch (expected: OutOfMemoryError) {
    }
  }
}
