package io.comraid.example.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import com.comraid.android.ComRaid
import com.comraid.android.ComRaidConfiguration
import com.comraid.android.ComRaidDiagnostics
import com.comraid.android.RemoteMessageEvent
import com.comraid.android.listeners.InAppMessageListener
import com.comraid.android.models.InAppButton
import com.comraid.android.models.InAppMessage
import com.google.firebase.FirebaseApp

class ExampleApplication : Application() {
  /** False until comraid.properties holds an App ID; SDK calls are disabled until then. */
  var comraidConfigured = false
    private set

  var firebaseConfigured = false
    private set

  /** The push shown in the example's own popup, or null. */
  var popup by mutableStateOf<RemoteMessageEvent?>(null)

  val foregroundHandler = ForegroundHandler(showPopup = { popup = it })

  private val openedDeliveries = mutableSetOf<String>()

  override fun onCreate() {
    super.onCreate()
    // Null when the app was built without google-services.json.
    firebaseConfigured = FirebaseApp.getApps(this).isNotEmpty()
    if (!firebaseConfigured) {
      EventLog.add("Firebase is not configured (no google-services.json): no push token")
    }

    val appId = BuildConfig.COMRAID_APP_ID
    if (appId.isBlank() || appId.endsWith("replace_me")) {
      EventLog.add("No App ID. Set comraid.appId in example/comraid.properties and rebuild")
      return
    }

    // Listeners go first so a notification tap that started this process is not missed.
    addListeners()
    ComRaidDiagnostics.addFailureListener { event ->
      val line = "${event.operation}: ${event.errorClass}" + (event.httpStatus?.let { " (HTTP $it)" } ?: "")
      EventLog.add("SDK failure: $line")
    }
    configureComRaid()
    comraidConfigured = true
    createChimeChannel()
    EventLog.add("configure: ${BuildConfig.COMRAID_API_BASE_URL}")
  }

  /** Called at launch, and again when the setting changes on the Local tab. A real app calls configure once. */
  fun configureComRaid() {
    ComRaid.configure(
      this,
      ComRaidConfiguration(
        appId = BuildConfig.COMRAID_APP_ID,
        apiBaseUrl = BuildConfig.COMRAID_API_BASE_URL,
        smallIconResourceId = R.drawable.ic_notification,
        displayForegroundNotifications = SampleState(this).displayForeground
      )
    )
  }

  /** Android 8+ takes the sound from the channel. For pushes, a Category with the sound `chime` makes one. */
  private fun createChimeChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(CHIME_CHANNEL_ID, "Chime", NotificationManager.IMPORTANCE_HIGH)
    // By name: the number behind R.raw.chime can change in an update, but a channel keeps its first sound.
    channel.setSound(
      "android.resource://$packageName/raw/chime".toUri(),
      AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
    )
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  private fun addListeners() {
    ComRaid.addNotificationOpenedListener { onOpened(it) }
    foregroundHandler.apply(SampleState(this).foregroundChoice)
    ComRaid.addBackgroundMessageListener {
      EventLog.add("received (background): title=${it.title} data=${it.data}")
    }
    ComRaid.addTokenRefreshListener { EventLog.add("push token refreshed") }
    ComRaid.addInAppMessageListener(
      object : InAppMessageListener {
        override fun didDisplay(message: InAppMessage) {
          EventLog.add("In-app message displayed: ${message.id}")
        }

        override fun didClick(message: InAppMessage, button: InAppButton) {
          EventLog.add("In-app message click: ${button.id}")
          button.deepLink?.let { route(it) }
        }
      }
    )
  }

  private fun onOpened(event: RemoteMessageEvent) {
    // A tap on an SDK-drawn Notification reaches this listener, then launches MainActivity with
    // the same payload, which consumeLaunchIntent reports again. Handle each Delivery once.
    val deliveryId = event.deliveryId
    if (deliveryId != null && !openedDeliveries.add(deliveryId)) return
    EventLog.add(
      "opened: title=${event.title} deliveryId=$deliveryId actionId=${event.actionId} " +
        "deepLink=${event.deepLink}"
    )
    event.deepLink?.let { route(it) }
  }

  /** The SDK never opens links itself. A real app would navigate to a screen here. */
  fun route(deepLink: String) {
    EventLog.add("route deep link: $deepLink")
  }

  companion object {
    const val CHIME_CHANNEL_ID = "example-chime"
  }
}
