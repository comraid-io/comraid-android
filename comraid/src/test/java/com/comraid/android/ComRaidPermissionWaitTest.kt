package com.comraid.android

import android.app.Activity
import android.content.pm.PackageManager
import com.comraid.android.internal.HttpRequest
import com.comraid.android.internal.HttpResponse
import com.comraid.android.internal.HttpTransport
import com.comraid.android.internal.InMemorySubscriptionStore
import com.comraid.android.internal.TokenProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Seam: public [ComRaid.requestPermission]. Two callers at once share one system prompt and
 * all get the answer; the no-Activity overload waits for a screen instead of losing the prompt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class ComRaidPermissionWaitTest {
  private lateinit var activity: Activity

  /** The system prompt the Activity was last asked to show; a new object for every prompt. */
  private fun prompt() = shadowOf(activity).lastRequestedPermission

  @Before
  fun setUp() {
    ComRaid.resetForTests()
    ComRaid.configureForTests(
      configuration = ComRaidConfiguration(appId = "cr_app_test", smallIconResourceId = 1),
      transport = object : HttpTransport {
        override fun execute(request: HttpRequest) = HttpResponse(statusCode = 500, body = "{}")
      },
      tokenProvider = TokenProvider { "fcm-token" },
      subscriptionStore = InMemorySubscriptionStore()
    )
    activity = Robolectric.buildActivity(Activity::class.java).setup().get()
  }

  private fun deny() = ComRaid.onRequestPermissionsResult(
    24_601,
    intArrayOf(PackageManager.PERMISSION_DENIED)
  )

  @Test
  fun second_call_joins_the_open_prompt_and_both_get_the_answer() {
    val results = mutableListOf<Boolean>()

    ComRaid.requestPermission(activity) { results += it }
    val first = prompt()
    ComRaid.requestPermission(activity) { results += it }
    assertNotNull(first)
    assertSame("only one system prompt", first, prompt())

    deny()
    assertEquals(listOf(false, false), results)
  }

  @Test
  fun a_new_call_after_the_answer_prompts_again() {
    ComRaid.requestPermission(activity) {}
    val first = prompt()
    deny()
    ComRaid.requestPermission(activity) {}
    assertNotSame(first, prompt())
  }

  @Test
  fun without_a_screen_it_waits_then_asks_when_one_appears() {
    val results = mutableListOf<Boolean>()

    ComRaid.requestPermission { results += it }
    assertNull("no Activity yet, nothing asked", prompt())
    assertEquals(emptyList<Boolean>(), results)

    ComRaid.handleActivityResumedForTests(activity)
    assertNotNull(prompt())

    deny()
    assertEquals(listOf(false), results)
  }

  @Test
  fun with_a_screen_showing_it_asks_right_away() {
    ComRaid.handleActivityResumedForTests(activity)

    ComRaid.requestPermission {}
    assertNotNull(prompt())
  }

  @Test
  fun after_the_screen_pauses_it_waits_again() {
    ComRaid.handleActivityResumedForTests(activity)
    ComRaid.handleActivityPausedForTests(activity)

    ComRaid.requestPermission {}
    assertNull(prompt())
  }
}
