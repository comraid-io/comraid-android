package io.comraid.example.android

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory log shown on screen and mirrored to Logcat (tag `ComRaidExample`). Newest first. */
object EventLog {
  private val main = Handler(Looper.getMainLooper())
  private val lines = ArrayDeque<String>()

  /** Set by the visible Activity; called on the main thread. */
  var onChange: (() -> Unit)? = null

  /** Safe from any thread. */
  fun add(message: String) {
    Log.i("ComRaidExample", message)
    main.post {
      val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
      lines.addFirst("$time  $message")
      while (lines.size > 200) lines.removeLast()
      onChange?.invoke()
    }
  }

  fun text(): String = lines.joinToString("\n")

  fun clear() {
    lines.clear()
    onChange?.invoke()
  }
}
