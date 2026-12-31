package io.comraid.example.android.ui

import android.app.Activity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.comraid.android.ComRaid
import io.comraid.example.android.EventLog
import io.comraid.example.android.SampleState

@Composable
fun AccountTab(activity: Activity, state: SampleState, actions: SampleActions, revision: Int) {
  val registered = remember(revision) { state.registered }
  val loggedIn = remember(revision) { state.userId != null }
  RegisterCard(activity, state, actions)
  LoginCard(state, actions, registered)
  AttributesCard(actions, loggedIn)
  ChannelsCard(actions, registered)
}

@Composable
private fun RegisterCard(activity: Activity, state: SampleState, actions: SampleActions) {
  SectionCard("This phone", "Registering needs Firebase and a reachable server.") {
    ButtonRow {
      Button(onClick = {
        actions.run("requestPermission") {
          ComRaid.requestPermission(activity) { granted ->
            // false means permission was denied, or it was granted and register failed.
            if (granted) state.registered = true
            EventLog.add("requestPermission: $granted")
            actions.onChanged()
          }
        }
      }) { Text("Request permission") }
      // requestPermission reports the answer by itself. This is for apps that show their own prompt.
      OutlinedButton(onClick = {
        actions.run("reportNotificationPermission") {
          ComRaid.reportNotificationPermission()
          val allowed = ComRaid.capabilities(activity).notificationsEnabled
          EventLog.add("reportNotificationPermission: allowed=$allowed" + if (state.registered) "" else " (register first)")
        }
      }) { Text("Report permission") }
      OutlinedButton(onClick = {
        actions.run("register") {
          EventLog.add("register: started")
          ComRaid.register { result ->
            if (result.isSuccess) state.registered = true
            EventLog.add(result.fold({ "register: ok" }, { "register failed: ${it.message}" }))
            actions.onChanged()
          }
        }
      }) { Text("Register") }
    }
  }
}

@Composable
private fun LoginCard(state: SampleState, actions: SampleActions, registered: Boolean) {
  var userId by rememberSaveable { mutableStateOf("") }
  var jwt by rememberSaveable { mutableStateOf("") }
  SectionCard("User", if (registered) null else "Register first.") {
    OutlinedTextField(userId, { userId = it }, Modifier.fillMaxWidth(), label = { Text("External user ID") }, singleLine = true)
    OutlinedTextField(jwt, { jwt = it }, Modifier.fillMaxWidth(), label = { Text("JWT (Identity verification only)") }, singleLine = true)
    ButtonRow {
      Button(enabled = registered && userId.isNotBlank(), onClick = {
        val id = userId.trim()
        actions.network("login", onSuccess = { state.userId = id }) { ComRaid.login(id, jwt.trim().ifEmpty { null }) }
      }) { Text("Login") }
      OutlinedButton(enabled = registered, onClick = {
        actions.network("logout", onSuccess = { state.userId = null }) { ComRaid.logout() }
      }) { Text("Logout") }
    }
  }
}

@Composable
private fun AttributesCard(actions: SampleActions, loggedIn: Boolean) {
  var key by rememberSaveable { mutableStateOf("plan") }
  var value by rememberSaveable { mutableStateOf("") }
  SectionCard("User attributes", if (loggedIn) "An empty value removes the attribute." else "Log in first.") {
    OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
    OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), label = { Text("Value") }, singleLine = true)
    Button(enabled = loggedIn && key.isNotBlank(), onClick = {
      actions.network("setAttributes") { ComRaid.setAttributes(mapOf(key.trim() to value.ifBlank { null })) }
    }) { Text("Save attribute") }
  }
}

@Composable
private fun ChannelsCard(actions: SampleActions, registered: Boolean) {
  SectionCard("What this user receives", if (registered) null else "Register first.") {
    Text("Push")
    ButtonRow {
      OutlinedButton(enabled = registered, onClick = { actions.network("optIn") { ComRaid.optIn() } }) { Text("Opt in") }
      OutlinedButton(enabled = registered, onClick = { actions.network("optOut") { ComRaid.optOut() } }) { Text("Opt out") }
    }
    Text("In-app messages")
    ButtonRow {
      OutlinedButton(enabled = registered, onClick = { actions.network("optInInApp") { ComRaid.optInInApp() } }) { Text("Opt in") }
      OutlinedButton(enabled = registered, onClick = { actions.network("optOutInApp") { ComRaid.optOutInApp() } }) { Text("Opt out") }
    }
  }
}
