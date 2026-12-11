package io.comraid.example.android

import android.content.Context
import androidx.core.content.edit

/**
 * What this sample has seen succeed. The SDK has no public "am I registered" call, so the app
 * remembers it here to know which buttons can work.
 */
class SampleState(context: Context) {
  private val prefs = context.getSharedPreferences("example_state", Context.MODE_PRIVATE)

  var registered: Boolean
    get() = prefs.getBoolean("registered", false)
    set(value) = prefs.edit { putBoolean("registered", value) }

  var userId: String?
    get() = prefs.getString("user_id", null)
    set(value) = prefs.edit { putString("user_id", value) }
}
