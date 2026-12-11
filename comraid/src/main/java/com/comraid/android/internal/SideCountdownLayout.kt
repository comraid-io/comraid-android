package com.comraid.android.internal

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.comraid.android.R
import com.comraid.android.models.ComRaidNotification
import java.text.DateFormat
import java.util.Date

/** Title and body on the left, the countdown on the right, under the system's notification header. */
internal object SideCountdownLayout {
  fun apply(
    context: Context,
    builder: NotificationCompat.Builder,
    notification: ComRaidNotification,
    endsAt: Long,
    finished: Boolean,
    now: Long
  ) {
    builder.setShowWhen(false)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
      // Nothing can tick down here, so say when it ends.
      val end = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(endsAt))
      builder.setContentText("${notification.body} ($end)")
      return
    }
    val views = RemoteViews(context.packageName, R.layout.comraid_countdown_side)
    views.setTextViewText(R.id.comraid_title, notification.title)
    views.setTextViewText(R.id.comraid_body, notification.body)
    val done = finished || endsAt <= now
    views.setViewVisibility(R.id.comraid_timer, if (done) View.GONE else View.VISIBLE)
    views.setViewVisibility(R.id.comraid_zero, if (done) View.VISIBLE else View.GONE)
    if (!done) {
      views.setChronometerCountDown(R.id.comraid_timer, true)
      views.setChronometer(R.id.comraid_timer, SystemClock.elapsedRealtime() + (endsAt - now), null, true)
    }
    builder
      .setStyle(NotificationCompat.DecoratedCustomViewStyle())
      .setCustomContentView(views)
      .setCustomBigContentView(views)
  }
}
