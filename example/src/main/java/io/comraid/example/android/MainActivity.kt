package io.comraid.example.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import com.comraid.android.ComRaid
import com.comraid.android.ComRaidNotification
import com.comraid.android.ComRaidScheduleRequest
import java.util.concurrent.Executors

class MainActivity : Activity() {
  private val app get() = application as ExampleApplication
  private lateinit var status: TextView

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_main)
    status = findViewById(R.id.status)
    val externalUserId = findViewById<EditText>(R.id.external_user_id)
    val jwt = findViewById<EditText>(R.id.jwt)

    onClick(R.id.request_permission) {
      ComRaid.requestPermission(this) { granted ->
        // false means permission was denied, or it was granted and register failed.
        EventLog.add("requestPermission: $granted")
        showStatus()
      }
    }
    onClick(R.id.register) {
      EventLog.add("register: started")
      ComRaid.register { result ->
        EventLog.add(
          result.fold({ "register: ok" }, { "register failed: ${it.message}" }),
        )
      }
    }
    onClick(R.id.login) {
      val id = externalUserId.text.toString()
      val token = jwt.text.toString().trim().ifEmpty { null }
      inBackground("login") { ComRaid.login(id, token) }
    }
    onClick(R.id.logout) { inBackground("logout") { ComRaid.logout() } }
    onClick(R.id.test_notification) {
      // Drawn on the device, not a Message: no Delivery and no ACKs. Tap it to test "opened".
      ComRaid.presentNotification(
        mapOf(
          "cr_title" to "Test notification",
          "cr_body" to "Tap to open comraidexample://orders/42",
          "cr_deep_link" to "comraidexample://orders/42",
        ),
      )
      val shown = ComRaid.capabilities(this).notificationsEnabled
      EventLog.add(if (shown) "presentNotification: posted" else "presentNotification: needs notification permission")
    }
    onClick(R.id.countdown_timer) {
      ComRaid.startTimer(
        ComRaidNotification(id = COUNTDOWN_ID, title = "Countdown", body = "2 minute timer"),
        durationMillis = 2 * 60_000L,
        showCountdown = true,
      )
      EventLog.add("startTimer: 2 minute countdown (needs notification permission to show)")
    }
    onClick(R.id.remove_countdown) {
      ComRaid.cancelTimer(COUNTDOWN_ID)
      EventLog.add("cancelTimer: countdown removed")
    }
    onClick(R.id.pinned_notification) {
      ComRaid.schedule(
        ComRaidScheduleRequest(
          notification = ComRaidNotification(
            id = PINNED_ID,
            title = "Pinned notification",
            body = "Stays until tapped or removed",
            pinned = true,
          ),
          triggerAtMillis = System.currentTimeMillis() + 1_000L,
        ),
      )
      EventLog.add("schedule: pinned notification in a few seconds")
    }
    onClick(R.id.remove_pinned) {
      ComRaid.cancel(PINNED_ID)
      EventLog.add("cancel: pinned notification removed")
    }
    findViewById<View>(R.id.clear_log).setOnClickListener { EventLog.clear() }

    // Skip on recreation and relaunch from Recents, which replay the original intent.
    val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
    if (savedInstanceState == null && !fromHistory) handleIntent(intent, coldStart = true)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIntent(intent, coldStart = false)
  }

  override fun onResume() {
    super.onResume()
    val log = findViewById<TextView>(R.id.event_log)
    EventLog.onChange = { log.text = EventLog.text() }
    log.text = EventLog.text()
    showStatus()
  }

  override fun onPause() {
    EventLog.onChange = null
    super.onPause()
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    ComRaid.onRequestPermissionsResult(requestCode, grantResults)
    showStatus()
  }

  private fun handleIntent(intent: Intent, coldStart: Boolean) {
    // A deep link from outside the app (adb, browser, another app).
    intent.dataString?.let { app.route(it) }
    // A Notification tap that put cr_* extras on the launch intent.
    if (app.comraidConfigured) ComRaid.consumeLaunchIntent(intent, coldStart)
  }

  private fun showStatus() {
    val notifications = ComRaid.capabilities(this).notificationsEnabled
    status.text = buildString {
      appendLine("ComRaid: " + if (app.comraidConfigured) "configured" else "no App ID")
      appendLine("Firebase: " + if (app.firebaseConfigured) "configured" else "no google-services.json")
      append("Notifications: " + if (notifications) "enabled" else "not enabled")
    }
  }

  /** SDK calls need an App ID; without one the button only says so. */
  private fun onClick(id: Int, action: () -> Unit) {
    findViewById<View>(id).setOnClickListener {
      if (!app.comraidConfigured) {
        EventLog.add("Set comraid.appId in example/comraid.properties and rebuild")
        return@setOnClickListener
      }
      runCatching(action).onFailure { EventLog.add("failed: ${it.message}") }
    }
  }

  /** login and logout do network I/O on the calling thread. */
  private fun inBackground(name: String, call: () -> Unit) {
    EventLog.add("$name: started")
    worker.execute {
      val result = runCatching(call)
      EventLog.add(result.fold({ "$name: ok" }, { "$name failed: ${it.message}" }))
    }
  }

  private companion object {
    const val COUNTDOWN_ID = "example-countdown"
    const val PINNED_ID = "example-pinned"
    val worker = Executors.newSingleThreadExecutor()
  }
}
