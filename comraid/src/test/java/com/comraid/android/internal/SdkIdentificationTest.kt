package com.comraid.android.internal

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class SdkIdentificationTest {
  private val version = SdkVersion.VALUE

  private fun assertIdentified(request: HttpRequest) {
    assertEquals("ComRaid-Android/$version", request.headers["User-Agent"])
    assertEquals("android/$version", request.headers["X-ComRaid-SDK"])
  }

  @Test
  fun sdkVersion_comes_from_gradle_properties() {
    val props = listOf("gradle.properties", "../gradle.properties").map(::File).first { it.isFile }.readText()
    val declared = Regex("(?m)^comraidVersion=(.+)$").find(props)!!.groupValues[1].trim()
    assertEquals(declared, version)
    assertTrue(version.isNotBlank())
  }

  @Test
  fun every_MobileApiClient_request_carries_identification_and_existing_headers() {
    val seen = mutableListOf<HttpRequest>()
    val transport = HttpTransport { request ->
      seen += request
      HttpResponse(
        200,
        """{"subscription_id":"s1","categories":[],"messages":[]}"""
      )
    }
    val api = MobileApiClient("cr_app_x", transport)
    api.register("tok", null)
    api.replaceToken("s1", "c", "tok", null)
    api.login("s1", "c", "u", null)
    api.logout("s1", "c")
    api.optOut("s1", "c", "push")
    api.optIn("s1", "c", "push")
    api.upsertAttributes("s1", "c", mapOf("a" to 1))
    api.reportActivityEnded("s1", "c", "act", "dismissed")
    api.session("s1", "c", null)
    api.listNotificationCategories()
    api.listInAppMessages("s1", "c")

    assertEquals(11, seen.size)
    seen.forEach {
      assertIdentified(it)
      assertEquals("cr_app_x", it.headers["X-ComRaid-App-Id"])
    }
    assertEquals("c", seen.last().headers["X-ComRaid-Subscription-Credential"])
  }

  @Test
  fun ack_sends_carry_identification() {
    val seen = mutableListOf<HttpRequest>()
    val queue = AckQueue(
      apiBaseUrl = "https://api.example.com",
      store = object : AckQueueStore {
        private val map = mutableMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String) {
          map[key] = value
        }
      },
      transport = HttpTransport { request ->
        seen += request
        HttpResponse(204, "")
      },
      clock = { 1_000L }
    )
    queue.enqueueFromPayload(
      AckKind.DELIVERED,
      mapOf("cr_delivery_id" to "d1", "cr_attribution_token" to "t1")
    )
    queue.flush()
    assertEquals(1, seen.size)
    assertIdentified(seen.single())
  }
}
