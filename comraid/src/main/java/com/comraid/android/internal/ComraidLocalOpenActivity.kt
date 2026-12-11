package com.comraid.android.internal

import android.app.Activity
import android.os.Bundle

/** Tap on a Local countdown or Pinned notification: forget it, then open the host. */
public class ComraidLocalOpenActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val id = intent?.getStringExtra(ComraidScheduler.EXTRA_ID)
    if (id != null) {
      LocalNotifications.remove(this, id)
      LocalNotifications.launchIntent(this, id, intent)?.let { runCatching { startActivity(it) } }
    }
    finish()
  }
}
