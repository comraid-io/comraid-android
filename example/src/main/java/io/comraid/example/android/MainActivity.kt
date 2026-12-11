package io.comraid.example.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.comraid.android.ComRaid
import io.comraid.example.android.ui.SampleActions
import io.comraid.example.android.ui.SampleApp
import io.comraid.example.android.ui.SampleTheme
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
  private val app get() = application as ExampleApplication

  /** Bumped whenever something the screen reads from the SDK may have changed. */
  private var revision by mutableIntStateOf(0)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val state = SampleState(this)
    val actions = SampleActions(
      isConfigured = { app.comraidConfigured },
      onChanged = { runOnUiThread { revision++ } },
      background = { worker.execute(it) }
    )
    setContent {
      SampleTheme {
        SampleApp(this, app, state, actions, revision)
      }
    }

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
    revision++
  }

  @Deprecated("The SDK asks for the permission through the classic callback")
  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
    @Suppress("DEPRECATION")
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    ComRaid.onRequestPermissionsResult(requestCode, grantResults)
    revision++
  }

  private fun handleIntent(intent: Intent, coldStart: Boolean) {
    // A deep link from outside the app (adb, browser, another app).
    intent.dataString?.let { app.route(it) }
    // A Notification tap that put cr_* extras on the launch intent.
    if (app.comraidConfigured) ComRaid.consumeLaunchIntent(intent, coldStart)
  }

  private companion object {
    val worker = Executors.newSingleThreadExecutor()
  }
}
