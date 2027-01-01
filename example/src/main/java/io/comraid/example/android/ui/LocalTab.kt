package io.comraid.example.android.ui

import android.app.Activity
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.comraid.android.ComRaid
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.ComRaidNotificationAction
import com.comraid.android.models.ComRaidScheduleRequest
import com.comraid.android.models.CountdownStyle
import com.comraid.android.models.FallbackPolicy
import com.comraid.android.models.SchedulePrecision
import com.comraid.android.models.TimerState
import io.comraid.example.android.EventLog
import io.comraid.example.android.ExampleApplication
import io.comraid.example.android.ForegroundChoice
import io.comraid.example.android.SampleState

private const val TIMER_ID = "example-countdown"
private const val PINNED_ID = "example-pinned"
private const val REMINDER_ID = "example-reminder"
private const val BUTTONS_ID = "example-buttons"

@Composable
fun LocalTab(activity: Activity, app: ExampleApplication, actions: SampleActions, revision: Int) {
  ForegroundCard(app, actions, revision)
  NotificationCard(activity, actions)
  ImageAndSoundCard(activity, actions)
  ButtonsCard(activity, actions)
  PinnedCard(actions)
  TimerCard(app, actions, revision)
  ReminderCard(app, actions, revision)
}

/** Both choices are about pushes from your server. Local notifications always show. */
@Composable
private fun ForegroundCard(app: ExampleApplication, actions: SampleActions, revision: Int) {
  val state = remember { SampleState(app) }
  val choice = remember(revision) { state.foregroundChoice }
  val setting = remember(revision) { state.displayForeground }
  SectionCard("When a push arrives while the app is open", "Adding a foreground handler lets the app decide what to show.") {
    Text("Handler")
    Choices(ForegroundChoice.entries.map { it.label to it }, choice) { picked ->
      actions.run("foreground handler") {
        state.foregroundChoice = picked
        app.foregroundHandler.apply(picked)
        EventLog.add("foreground handler: ${picked.label}")
      }
    }
    Text("displayForegroundNotifications")
    // Choices treats null as "nothing selected", so "not set" needs a name of its own.
    Choices(listOf("Not set" to "null", "true" to "true", "false" to "false"), setting.toString()) { picked ->
      actions.run("configure") {
        state.displayForeground = picked.toBooleanStrictOrNull()
        app.configureComRaid()
        EventLog.add("displayForegroundNotifications: " + if (picked == "null") "not set" else picked)
      }
    }
  }
}

@Composable
private fun NotificationCard(activity: Activity, actions: SampleActions) {
  SectionCard("Local notification", "Drawn on this phone: no server and no delivery reports.") {
    Button(onClick = {
      actions.run("presentNotification") {
        ComRaid.presentNotification(
          mapOf(
            "cr_title" to "Local notification",
            "cr_body" to "Tap to open comraidexample://orders/42",
            "cr_deep_link" to "comraidexample://orders/42"
          )
        )
        val shown = ComRaid.capabilities(activity).notificationsEnabled
        EventLog.add(if (shown) "presentNotification: posted" else "presentNotification: needs notification permission")
      }
    }) { Text("Show local notification") }
  }
}

@Composable
private fun ImageAndSoundCard(activity: Activity, actions: SampleActions) {
  SectionCard("Image and sound", "Shows a picture and plays res/raw/chime. The picture needs internet access.") {
    Button(onClick = {
      actions.run("presentNotification") {
        ComRaid.presentNotification(
          mapOf(
            "cr_title" to "Image and chime",
            "cr_body" to "Expand to see the picture",
            "cr_image_url" to "https://comraid.io/og.png",
            // The channel's sound on Android 8 and later, cr_sound on older versions.
            "cr_android_channel_id" to ExampleApplication.CHIME_CHANNEL_ID,
            "cr_sound" to "chime"
          )
        )
        val shown = ComRaid.capabilities(activity).notificationsEnabled
        EventLog.add("image and chime: " + if (shown) "posted" else "needs notification permission")
      }
    }) { Text("Show with image and chime") }
  }
}

/** The same content for "now" and "later". The tap is logged with its actionId in ExampleApplication. */
private fun quizNotification() = ComRaidNotification(
  id = BUTTONS_ID,
  title = "Daily quiz",
  body = "Ten questions are waiting",
  data = mapOf("quiz_id" to "42"),
  actions = listOf(
    ComRaidNotificationAction(id = "start_quiz", text = "Start quiz"),
    ComRaidNotificationAction(id = "later", text = "Later")
  )
)

@Composable
private fun ButtonsCard(activity: Activity, actions: SampleActions) {
  SectionCard("Action buttons", "Tap the notification or a button: the event log shows which one.") {
    ButtonRow {
      Button(onClick = {
        actions.run("presentLocalNotification") {
          ComRaid.presentLocalNotification(quizNotification())
          val shown = ComRaid.capabilities(activity).notificationsEnabled
          EventLog.add("presentLocalNotification: " + if (shown) "posted" else "needs notification permission")
        }
      }) { Text("Show with buttons") }
      OutlinedButton(onClick = {
        actions.run("schedule") {
          ComRaid.schedule(
            ComRaidScheduleRequest(notification = quizNotification(), triggerAtMillis = System.currentTimeMillis() + 10_000L)
          )
          EventLog.add("schedule: with buttons in about 10 seconds")
        }
      }) { Text("Schedule (10 s)") }
      OutlinedButton(onClick = {
        actions.run("cancel") {
          ComRaid.cancel(BUTTONS_ID)
          EventLog.add("cancel: notification with buttons removed")
        }
      }) { Text("Remove") }
    }
  }
}

@Composable
private fun PinnedCard(actions: SampleActions) {
  SectionCard("Pinned notification", "Stays until tapped or removed. Android 14 and later still lets you swipe it away.") {
    ButtonRow {
      Button(onClick = {
        actions.run("schedule") {
          ComRaid.schedule(
            ComRaidScheduleRequest(
              notification = ComRaidNotification(
                id = PINNED_ID,
                title = "Pinned notification",
                body = "Stays until removed",
                pinned = true
              ),
              triggerAtMillis = System.currentTimeMillis() + 1_000L
            )
          )
          EventLog.add("schedule: pinned notification in a second")
        }
      }) { Text("Show pinned") }
      OutlinedButton(onClick = {
        actions.run("cancel") {
          ComRaid.cancel(PINNED_ID)
          EventLog.add("cancel: pinned notification removed")
        }
      }) { Text("Remove pinned") }
    }
  }
}

@Composable
private fun TimerCard(app: ExampleApplication, actions: SampleActions, revision: Int) {
  var seconds by remember { mutableLongStateOf(120L) }
  var countdown by rememberSaveable { mutableStateOf(true) }
  var style by rememberSaveable { mutableStateOf(CountdownStyle.RIGHT_SIDE) }
  val state = remember(revision) {
    if (app.comraidConfigured) ComRaid.timers().firstOrNull { it.id == TIMER_ID }?.state else null
  }
  SectionCard("Timer", "State: " + (state?.name?.lowercase() ?: "not started")) {
    Choices(listOf("30 s" to 30L, "2 min" to 120L, "5 min" to 300L), seconds) { seconds = it }
    SwitchRow("Show a Countdown Notification", countdown) { countdown = it }
    if (countdown) {
      Text("Countdown style")
      Choices(listOf("Top" to CountdownStyle.TOP, "Right side" to CountdownStyle.RIGHT_SIDE), style) { style = it }
    }
    ButtonRow {
      Button(onClick = {
        actions.run("startTimer") {
          ComRaid.startTimer(
            ComRaidNotification(id = TIMER_ID, title = "Timer", body = "Time is up"),
            durationMillis = seconds * 1_000L,
            showCountdown = countdown,
            countdownStyle = style
          )
          EventLog.add("startTimer: $seconds seconds" + if (countdown) " with countdown" else "")
        }
      }) { Text("Start timer") }
      OutlinedButton(enabled = state == TimerState.RUNNING, onClick = {
        actions.run("pauseTimer") {
          val left = ComRaid.pauseTimer(TIMER_ID).remainingDurationMillis / 1_000
          EventLog.add("pauseTimer: $left seconds left")
        }
      }) { Text("Pause") }
      OutlinedButton(enabled = state == TimerState.PAUSED, onClick = {
        actions.run("resumeTimer") {
          ComRaid.resumeTimer(TIMER_ID)
          EventLog.add("resumeTimer: running again")
        }
      }) { Text("Resume") }
      OutlinedButton(enabled = state == TimerState.RUNNING || state == TimerState.PAUSED, onClick = {
        actions.run("cancelTimer") {
          ComRaid.cancelTimer(TIMER_ID)
          EventLog.add("cancelTimer: cancelled")
        }
      }) { Text("Cancel") }
    }
  }
}

@Composable
private fun ReminderCard(app: ExampleApplication, actions: SampleActions, revision: Int) {
  var minutes by remember { mutableLongStateOf(1L) }
  var exact by rememberSaveable { mutableStateOf(false) }
  val pending = remember(revision) {
    app.comraidConfigured && ComRaid.pendingSchedules().any { it.notification.id == REMINDER_ID }
  }
  SectionCard("Scheduled reminder", if (pending) "A reminder is waiting." else "Nothing is scheduled.") {
    Choices(listOf("1 min" to 1L, "5 min" to 5L, "15 min" to 15L), minutes) { minutes = it }
    SwitchRow("Exact time (inexact if not allowed)", exact) { exact = it }
    ButtonRow {
      Button(onClick = {
        actions.run("schedule") {
          val result = ComRaid.schedule(
            ComRaidScheduleRequest(
              notification = ComRaidNotification(id = REMINDER_ID, title = "Reminder", body = "Scheduled $minutes min ago"),
              triggerAtMillis = System.currentTimeMillis() + minutes * 60_000L,
              precision = if (exact) SchedulePrecision.EXACT else SchedulePrecision.INEXACT,
              fallbackPolicy = FallbackPolicy.USE_INEXACT
            )
          )
          EventLog.add("schedule: in $minutes min, ${result.appliedPrecision.name.lowercase()}")
        }
      }) { Text("Schedule reminder") }
      OutlinedButton(enabled = pending, onClick = {
        actions.run("cancel") {
          ComRaid.cancel(REMINDER_ID)
          EventLog.add("cancel: reminder removed")
        }
      }) { Text("Cancel reminder") }
    }
  }
}
