package io.comraid.example.android.ui

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.comraid.android.ComRaidConsent
import com.comraid.android.ComRaidDiagnostics
import com.comraid.android.ComRaidLogLevel
import io.comraid.example.android.EventLog

@Composable
fun DiagnosticsTab(context: Context, actions: SampleActions, revision: Int) {
  val consent = remember(revision) { ComRaidDiagnostics.getConsent(context) }
  val enabled = remember(revision) { ComRaidDiagnostics.isReportingEnabled(context) }
  var level by remember { mutableStateOf<ComRaidLogLevel?>(null) }

  SectionCard("Consent", "Reports are sent only when granted. Pending keeps them on the phone.") {
    Choices(
      listOf("Granted" to ComRaidConsent.GRANTED, "Pending" to ComRaidConsent.PENDING, "Not granted" to ComRaidConsent.NOT_GRANTED),
      consent
    ) { choice ->
      actions.run("setConsent") {
        ComRaidDiagnostics.setConsent(context, choice)
        EventLog.add("setConsent: $choice")
      }
    }
  }
  SectionCard("Failure reporting") {
    SwitchRow("Send failure reports", enabled) { value ->
      actions.run("setReportingEnabled") {
        ComRaidDiagnostics.setReportingEnabled(context, value)
        EventLog.add("setReportingEnabled: $value")
      }
    }
  }
  SectionCard("Log level", "How much the SDK writes to Logcat. Resets when the app restarts.") {
    Choices(
      listOf(
        "None" to ComRaidLogLevel.NONE,
        "Error" to ComRaidLogLevel.ERROR,
        "Warn" to ComRaidLogLevel.WARN,
        "Info" to ComRaidLogLevel.INFO,
        "Debug" to ComRaidLogLevel.DEBUG
      ),
      level
    ) { choice ->
      level = choice
      actions.run("setLogLevel") { ComRaidDiagnostics.setLogLevel(choice) }
    }
  }
  SectionCard("Try a failure") {
    Text("Turn Wi-Fi and mobile data off, then tap Register on the Account tab. The failure appears in the event log.")
  }
}
