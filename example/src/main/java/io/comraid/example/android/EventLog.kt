package io.comraid.example.android

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory log shown on screen and mirrored to Logcat (tag `ComRaidExample`). Newest first. */
object EventLog {
  private val main = Handler(Looper.getMainLooper())
  val lines = mutableStateListOf<String>()

  /** Safe from any thread. */
  fun add(message: String) {
    Log.i("ComRaidExample", message)
    main.post {
      val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
      lines.add(0, "$time  $message")
      while (lines.size > 200) lines.removeAt(lines.lastIndex)
    }
  }

  fun clear() {
    lines.clear()
  }
}
