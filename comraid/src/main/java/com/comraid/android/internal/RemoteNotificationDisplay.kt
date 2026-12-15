package com.comraid.android.internal

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.comraid.android.ComRaidConfiguration
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.Operations
import com.comraid.android.models.ComRaidNotification
import com.comraid.android.models.CountdownStyle
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal object RemoteNotificationDisplay {
  internal const val EXTRA_DELIVERY_ID = "comraid.deliveryId"
  private const val IMAGE_TIMEOUT_MS = 10_000
  private const val IMAGE_MAX_BYTES = 5 * 1024 * 1024
  private const val IMAGE_MAX_EDGE_PX = 1440

  /** How long [showNow] waits for a notification that is drawn on another thread. */
  private const val SHOW_WAIT_MS = 30_000L

  /** What became of a push the SDK was asked to draw. */
  enum class Outcome {
    /** It is on screen. */
    POSTED,

    /** Not drawn on purpose (empty title, a countdown that already ended): the device did receive it. */
    SKIPPED,

    /** Could not be drawn: notifications are off for the app, or the channel is switched off. */
    BLOCKED
  }

  /**
   * Like [show], but waits for the notification and says what became of it, so the delivered report
   * is only sent for a push that a person could actually see.
   */
  fun showNow(context: Context, configuration: ComRaidConfiguration, data: Map<String, String>): Outcome {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      try {
        return showBlocking(context, configuration, data)
      } catch (e: Exception) {
        Diag.forContext(context).throwable(Operations.PUSH_DISPLAY, e)
        throw e
      }
    }
    val appContext = context.applicationContext
    val outcome = AtomicReference<Outcome?>(null)
    val worker = thread(name = "comraid-notification", isDaemon = true) {
      runCatching { showBlocking(appContext, configuration, data) }
        .onSuccess { outcome.set(it) }
        .onFailure { Diag.forContext(appContext).throwable(Operations.PUSH_DISPLAY, it) }
    }
    worker.join(SHOW_WAIT_MS)
    return outcome.get() ?: Outcome.BLOCKED
  }

  /**
   * Posts an SDK-drawn tray item. Downloading the image and re-syncing channels are network I/O,
   * so calls from the main thread (for example `presentNotification`) hop to a background thread.
   */
  fun show(context: Context, configuration: ComRaidConfiguration, data: Map<String, String>) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      val appContext = context.applicationContext
      thread(name = "comraid-notification", isDaemon = true) {
        runCatching { showBlocking(appContext, configuration, data) }
          .onFailure { Diag.forContext(appContext).throwable(Operations.PUSH_DISPLAY, it) }
      }
    } else {
      try {
        showBlocking(context, configuration, data)
      } catch (e: Exception) {
        Diag.forContext(context).throwable(Operations.PUSH_DISPLAY, e)
        throw e
      }
    }
  }

  private fun showBlocking(context: Context, configuration: ComRaidConfiguration, data: Map<String, String>): Outcome {
    val display = PushPayload.display(data)
    val title = display.title.ifBlank { return Outcome.SKIPPED }
    // A Countdown Notification that arrives after its end is never shown.
    if (display.countdownEndsAt != null && display.countdownEndsAt <= System.currentTimeMillis()) return Outcome.SKIPPED
    val body = display.body
    val channelId = NotificationChannels.resolveChannelId(context, configuration, display.androidChannelId)
    // Nothing to do if the person cannot see it: decide before the slow work (the image download).
    if (!canPost(context, channelId)) return Outcome.BLOCKED
    val deliveryId = data["cr_delivery_id"] ?: "comraid-remote"
    val notificationId = deliveryId.hashCode() and Int.MAX_VALUE

    // Same semantics as FCM `android.notification.tag`: a newer push in the thread replaces the older one.
    val postTag = display.threadId
    val postId = if (postTag != null) 0 else notificationId

    val contentIntent = PendingIntent.getActivity(
      context,
      notificationId,
      ComraidNotificationOpenActivity.contentIntent(context, data),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val builder = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(configuration.smallIconResourceId)
      .setContentTitle(title)
      .setContentText(body)
      .setAutoCancel(true)
      .setContentIntent(contentIntent)
      // Android 8+ takes importance from the channel; this only applies to older devices.
      .setPriority(if (display.highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)

    configuration.accentColor?.let { builder.setColor(it) }
    display.badge?.let { builder.setNumber(it) }
    display.threadId?.let { builder.setGroup(it) }
    // Android 8+ plays the channel's sound; a per-message sound only applies to older devices.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      NotificationChannels.rawSoundUri(context, display.sound)?.let { builder.setSound(it) }
    }

    // A right-side countdown owns the whole content area, so it has no room for a picture.
    val sideEndsAt = display.countdownEndsAt?.takeIf { display.countdownStyle == CountdownStyle.RIGHT_SIDE }
    val image = if (sideEndsAt == null) display.imageUrl?.let { loadImage(it) } else null
    if (image != null) {
      builder
        .setLargeIcon(image)
        .setStyle(
          NotificationCompat.BigPictureStyle()
            .bigPicture(image)
            .bigLargeIcon(null as Bitmap?)
            .setSummaryText(body)
        )
    } else if (body.isNotBlank() && sideEndsAt == null) {
      builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
    }

    data["cr_delivery_id"]?.trim()?.takeIf { it.isNotEmpty() }?.let { id ->
      builder.addExtras(Bundle().apply { putString(EXTRA_DELIVERY_ID, id) })
    }
    val pinned = display.pinnedUntil != null && display.pinnedUntil > System.currentTimeMillis()

    addActions(context, builder, data, pinned, postTag, postId)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      return Outcome.BLOCKED
    }
    // Read the clock again: loading the image above takes time.
    val now = System.currentTimeMillis()
    if (display.countdownEndsAt != null && display.countdownEndsAt <= now) return Outcome.SKIPPED
    // The countdown end replaces the pinned limit.
    val expiresAt = display.countdownEndsAt ?: display.pinnedUntil?.takeIf { it > now }
    // The header chronometer belongs to the top style; the side style draws its own timer.
    NotificationOptions.apply(builder, pinned, display.countdownEndsAt.takeIf { sideEndsAt == null }, expiresAt, now)
    if (sideEndsAt != null) {
      // Tracked like a timer's countdown: at zero the system removes it and the receiver redraws it at 00:00.
      val tracked = ComRaidNotification(id = deliveryId, title = title, body = body, channelId = channelId, pinned = pinned)
      SideCountdownLayout.apply(context, builder, tracked, sideEndsAt, finished = false, now = now)
      builder.setDeleteIntent(LocalNotifications.dismissIntent(context, deliveryId))
      ShownStore(context).put(
        ShownNotification(
          tracked,
          countdownEndsAt = sideEndsAt,
          expiresAt = sideEndsAt,
          countdownStyle = CountdownStyle.RIGHT_SIDE,
          remoteData = data
        )
      )
    }
    NotificationManagerCompat.from(context).notify(postTag, postId, builder.build())
    NotificationOptions.armExpiry(context, postTag, postId, expiresAt)
    // Posted: that is the outcome (a missing permission or an empty title is not a failure of the SDK).
    Diag.forContext(context).success(Operations.PUSH_DISPLAY)
    return Outcome.POSTED
  }

  /** Whether the person can see a notification on [channelId]: allowed for the app, and the channel is not off. */
  private fun canPost(context: Context, channelId: String): Boolean {
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = manager.getNotificationChannel(channelId)
      if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) return false
    }
    return true
  }

  /** Adds the push's action buttons. A pinned notification must also go on a button tap. */
  fun addActions(
    context: Context,
    builder: NotificationCompat.Builder,
    data: Map<String, String>,
    pinned: Boolean,
    removeTag: String?,
    removeId: Int
  ) {
    val deliveryId = data["cr_delivery_id"] ?: "comraid-remote"
    PushPayload.actions(data).forEach { action ->
      val actionIntent = PendingIntent.getActivity(
        context,
        (deliveryId + action.id).hashCode() and Int.MAX_VALUE,
        ComraidNotificationOpenActivity.contentIntent(context, data, actionId = action.id).apply {
          // Android only auto-cancels on a body tap; a Pinned one must also go on a button tap.
          if (pinned) {
            putExtra(ComraidNotificationOpenActivity.EXTRA_REMOVE_ID, removeId)
            putExtra(ComraidNotificationOpenActivity.EXTRA_REMOVE_TAG, removeTag)
          }
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      builder.addAction(actionIconResId(context, action.icon), action.text, actionIntent)
    }
  }

  /** Removes the shown push of a Delivery. Does nothing when it is not on screen. */
  fun remove(context: Context, deliveryId: String) {
    // A pushed right-side countdown is tracked, and may be showing its resting 00:00 form.
    if (ShownStore(context).get(deliveryId)?.remoteData != null) LocalNotifications.remove(context, deliveryId)
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.activeNotifications
      .filter { it.notification.extras.getString(EXTRA_DELIVERY_ID) == deliveryId }
      .forEach { NotificationOptions.cancel(context, it.tag, it.id) }
  }

  /** Host drawable named by `content.push.actions[].icon`, or 0 (text-only button) when absent. */
  @SuppressLint("DiscouragedApi") // the sender names the host resource at run time
  private fun actionIconResId(context: Context, icon: String?): Int {
    val name = icon?.trim()?.takeIf { it.isNotEmpty() } ?: return 0
    return context.resources.getIdentifier(name, "drawable", context.packageName)
  }

  private fun loadImage(url: String): Bitmap? = runCatching {
    if (!url.startsWith("https://") && !url.startsWith("http://")) return null
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
      connection.connectTimeout = IMAGE_TIMEOUT_MS
      connection.readTimeout = IMAGE_TIMEOUT_MS
      connection.instanceFollowRedirects = true
      if (connection.responseCode !in 200..299) return null
      val bytes = connection.inputStream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          total += read
          if (total > IMAGE_MAX_BYTES) return null
          out.write(buffer, 0, read)
        }
        out.toByteArray()
      }
      decodeScaled(bytes)
    } finally {
      connection.disconnect()
    }
  }.getOrNull()

  private fun decodeScaled(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= IMAGE_MAX_EDGE_PX) {
      sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
  }
}
