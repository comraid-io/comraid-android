package com.comraid.android

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance seam: root README method reference vs gap matrix §3 (Android public ComRaid).
 * Depth B: each public method has a signature-style heading; Errors + docs cross-link;
 * mobileSubscriptionSession documented as automatic (no public SDK method).
 */
class ReadmeMethodReferenceParityTest {
  private val readme by lazy {
    locate("README.md", "../README.md").readText()
  }

  @Test
  fun coversPublicComRaidMethodsFromGapMatrix() {
    val methods = listOf(
      "configure",
      "capabilities",
      "requestPermission",
      "onRequestPermissionsResult",
      "register",
      "registerBlocking",
      "onPushTokenRefresh",
      "getToken",
      "getInitialNotification",
      "consumeLaunchIntent",
      "presentNotification",
      "presentLocalNotification",
      "removeNotification",
      "setBackgroundHandlerRegistered",
      "login",
      "logout",
      "optOut",
      "optIn",
      "setDeviceProperties",
      "setAttributes",
      "acknowledgeDelivered",
      "acknowledgeOpened",
      "flushAcks",
      "schedule",
      "startTimer",
      "pauseTimer",
      "resumeTimer",
      "cancelTimer",
      "timers",
      "cancel",
      "pendingSchedules",
      "setInAppMessagePresenter",
      "addInAppMessageListener",
      "removeInAppMessageListener",
      "addTrigger",
      "addTriggers",
      "removeTrigger",
      "clearTriggers",
      "getTriggers",
      "setInAppMessagesPaused",
      "isInAppMessagesPaused",
      "optOutInApp",
      "optInInApp",
      "liveActivities",
      "endLiveActivity"
    )
    val missing = methods.filterNot { method ->
      readme.contains("### `$method") || readme.contains("### `ComRaid.$method")
    }
    assertTrue(
      "README Depth B must document each public method (gap matrix §3). Missing: $missing",
      missing.isEmpty()
    )
  }

  @Test
  fun documentsErrorsAndAutomaticSession() {
    assertTrue(
      "README must include an Errors subsection for ComRaidException",
      readme.contains("## Errors") && readme.contains("ComRaidException")
    )
    assertTrue(
      "README must note session is automatic (no public SDK method)",
      readme.contains("/session") &&
        readme.contains("no") &&
        (readme.contains("public `session`") || readme.contains("hosts do not call"))
    )
    assertTrue(
      "README must list automatically collected Properties",
      readme.contains("app_version") &&
        readme.contains("sdk_version") &&
        readme.contains("timezone")
    )
  }

  @Test
  fun crossLinksCanonicalDocsAndroidPage() {
    assertTrue(
      "README must cross-link https://docs.comraid.io/sdks/android",
      readme.contains("https://docs.comraid.io/sdks/android")
    )
  }

  @Test
  fun includesClusteredLifecycleExamples() {
    val markers = listOf(
      "```kotlin",
      "configure",
      "login",
      "schedule",
      "acknowledgeDelivered"
    )
    markers.forEach { marker ->
      assertTrue("clustered examples should mention $marker", readme.contains(marker))
    }
  }

  private fun locate(vararg candidates: String): File = candidates.map(::File).firstOrNull { it.isFile }
    ?: error("could not locate ${candidates.joinToString()} from ${System.getProperty("user.dir")}")
}
