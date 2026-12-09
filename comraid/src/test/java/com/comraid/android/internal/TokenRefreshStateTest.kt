package com.comraid.android.internal

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TokenRefreshStateTest {
  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun flag_persists_across_instances_until_cleared() {
    TokenRefreshState(context).clear()
    assertFalse(TokenRefreshState(context).isDirty)
    TokenRefreshState(context).markDirty()
    assertTrue(TokenRefreshState(context).isDirty)
    TokenRefreshState(context).clear()
    assertFalse(TokenRefreshState(context).isDirty)
  }

  @Test
  fun failed_refresh_keeps_flag_and_schedules_retry() {
    val state = TokenRefreshState(context)
    state.clear()
    var scheduled = 0

    val ok = TokenRefreshRetry.attempt(state, refresh = { error("offline") }, scheduleRetry = { scheduled++ })

    assertFalse(ok)
    assertTrue(state.isDirty)
    assertEquals(1, scheduled)
  }

  @Test
  fun successful_refresh_clears_flag_without_retry() {
    val state = TokenRefreshState(context)
    state.markDirty()
    var scheduled = 0

    val ok = TokenRefreshRetry.attempt(state, refresh = {}, scheduleRetry = { scheduled++ })

    assertTrue(ok)
    assertFalse(state.isDirty)
    assertEquals(0, scheduled)
  }
}
