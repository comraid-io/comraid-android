package io.comraid.example.android.ui

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.comraid.android.ComRaid
import com.comraid.android.RemoteMessageEvent
import io.comraid.example.android.EventLog
import io.comraid.example.android.ExampleApplication
import io.comraid.example.android.SampleState

private enum class Tab(val title: String) { Local("Local"), Account("Account"), Diagnostics("Diagnostics") }

@Composable
fun SampleApp(activity: Activity, app: ExampleApplication, state: SampleState, actions: SampleActions, revision: Int) {
  var tab by rememberSaveable { mutableStateOf(Tab.Local) }
  app.popup?.let { event -> PushPopup(event, actions, onClose = { app.popup = null }) }
  // One scroll position per tab, so a tab never opens halfway down because of another.
  val scrolls = Tab.entries.associateWith { rememberScrollState() }
  Scaffold(
    modifier = Modifier.imePadding(),
    bottomBar = {
      Column {
        LogPanel()
        NavigationBar {
          Tab.entries.forEach { item ->
            val icon = when (item) {
              Tab.Local -> Icons.Filled.Notifications
              Tab.Account -> Icons.Filled.Person
              Tab.Diagnostics -> Icons.Filled.Info
            }
            NavigationBarItem(
              selected = item == tab,
              onClick = { tab = item },
              icon = { Icon(icon, contentDescription = null) },
              label = { Text(item.title) }
            )
          }
        }
      }
    }
  ) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(scrolls.getValue(tab)).padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      StatusCard(activity, app, state, revision)
      when (tab) {
        Tab.Local -> LocalTab(activity, app, actions, revision)
        Tab.Account -> AccountTab(activity, state, actions, revision)
        Tab.Diagnostics -> DiagnosticsTab(activity, actions, revision)
      }
    }
  }
}

/** The app's own UI for a push. The SDK cannot see a tap here, so the app reports it as opened. */
@Composable
private fun PushPopup(event: RemoteMessageEvent, actions: SampleActions, onClose: () -> Unit) {
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(event.title ?: "New message") },
    text = { event.body?.let { Text(it) } },
    confirmButton = {
      TextButton(onClick = {
        onClose()
        actions.run("acknowledgeOpened") {
          val deliveryId = event.deliveryId ?: return@run
          val token = event.attributionToken ?: return@run
          ComRaid.acknowledgeOpened(deliveryId, token)
          EventLog.add("acknowledgeOpened: from the popup")
        }
      }) { Text("Open") }
    },
    dismissButton = { TextButton(onClick = onClose) { Text("Close") } }
  )
}

@Composable
private fun StatusCard(activity: Activity, app: ExampleApplication, state: SampleState, revision: Int) {
  val capabilities = remember(revision) { ComRaid.capabilities(activity) }
  val registered = remember(revision) { state.registered }
  val userId = remember(revision) { state.userId }
  fun yesNo(value: Boolean) = if (value) "yes" else "no"
  SectionCard("Status") {
    Text("SDK configured: " + if (app.comraidConfigured) "yes" else "no, set comraid.appId")
    Text("Firebase: " + if (app.firebaseConfigured) "configured" else "no google-services.json")
    Text("Notifications allowed: " + yesNo(capabilities.notificationsEnabled))
    Text("Exact alarms allowed: " + yesNo(capabilities.exactAlarmsAvailable))
    Text("Registered: " + yesNo(registered))
    Text("Logged in as: " + (userId ?: "nobody"))
  }
}

@Composable
private fun LogPanel() {
  var expanded by rememberSaveable { mutableStateOf(false) }
  Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Event log", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = { EventLog.clear() }) { Text("Clear") }
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Collapse" else "Expand") }
      }
      LazyColumn(Modifier.fillMaxWidth().heightIn(min = 48.dp, max = if (expanded) 320.dp else 72.dp)) {
        items(EventLog.lines) { line ->
          Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
      }
    }
  }
}
