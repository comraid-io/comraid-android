package com.comraid.android.internal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileApiClientCategoriesTest {
  @Test
  fun listNotificationCategories_reads_android_sound() {
    val body = """
      {"categories":[
        {"slug":"orders","name":"Orders","android_channel_id":"orders","android_importance":"high","android_sound":"chime"},
        {"slug":"general","name":"General","android_channel_id":"general"}
      ]}
    """.trimIndent()
    val api = MobileApiClient("cr_app_test", HttpTransport { HttpResponse(200, body) })

    val categories = api.listNotificationCategories()

    assertEquals(2, categories.size)
    assertEquals("chime", categories[0].androidSound)
    assertNull(categories[1].androidSound)
  }

  @Test
  fun listNotificationCategories_reads_lockscreen_visibility_and_badge() {
    val body = """
      {"categories":[
        {"slug":"secret","name":"Secret","android_channel_id":"secret","android_lockscreen_visibility":"secret","android_badge":false},
        {"slug":"general","name":"General","android_channel_id":"general"}
      ]}
    """.trimIndent()
    val api = MobileApiClient("cr_app_test", HttpTransport { HttpResponse(200, body) })

    val categories = api.listNotificationCategories()

    assertEquals("secret", categories[0].androidLockscreenVisibility)
    assertFalse(categories[0].androidBadge)
    // An older server omits both: keep the phone's visibility and the badge on.
    assertEquals("default", categories[1].androidLockscreenVisibility)
    assertTrue(categories[1].androidBadge)
  }

  @Test
  fun listNotificationCategories_reads_sound_off() {
    val body = """{"categories":[{"slug":"q","name":"Quiet","android_channel_id":"q","android_sound":"off"}]}"""
    val api = MobileApiClient("cr_app_test", HttpTransport { HttpResponse(200, body) })

    assertEquals("off", api.listNotificationCategories()[0].androidSound)
  }
}
