package com.comraid.android.internal

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SubscriptionStoreRecoveryTest {
  private fun plainPrefs(name: String): SharedPreferences =
    RuntimeEnvironment.getApplication().getSharedPreferences(name, 0)

  @Test
  fun recreatesAfterOneFailure() {
    var calls = 0
    var recovered = 0
    val store = SharedPreferencesSubscriptionStore(
      preferencesFactory = {
        if (calls++ == 0) throw java.security.GeneralSecurityException("bad key")
        plainPrefs("recreate")
      },
      recover = { recovered++ },
    )
    assertNull(store.subscriptionId)
    store.save("id1", "cred")
    assertEquals("id1", store.subscriptionId)
    assertEquals("cred", store.credential)
    assertEquals(1, recovered)
    assertEquals(2, calls)
  }

  @Test
  fun fallsBackToMemoryWhenAlwaysFailing() {
    val store = SharedPreferencesSubscriptionStore(
      preferencesFactory = { throw java.io.IOException("broken") },
      recover = { },
    )
    assertNull(store.subscriptionId)
    store.save("id2", "c")
    store.setExternalUserId("u")
    assertEquals("id2", store.subscriptionId)
    assertEquals("c", store.credential)
    assertEquals("u", store.externalUserId)
    store.clear()
    assertNull(store.subscriptionId)
  }

  @Test
  fun recoversWhenReadFailsAfterCreation() {
    var calls = 0
    val broken = object : SharedPreferences by plainPrefs("broken") {
      override fun getString(key: String?, defValue: String?): String? =
        throw SecurityException("decrypt failed")
    }
    val store = SharedPreferencesSubscriptionStore(
      preferencesFactory = { if (calls++ == 0) broken else plainPrefs("fresh") },
      recover = { },
    )
    store.save("id3", null)
    assertEquals("id3", store.subscriptionId)
  }

  @Test
  fun healthyPathPersists() {
    val store = SharedPreferencesSubscriptionStore(
      preferencesFactory = { plainPrefs("healthy") },
      recover = { error("should not recover") },
    )
    store.save("a", "b")
    assertEquals("a", store.subscriptionId)
    assertEquals("b", store.credential)
  }
}
