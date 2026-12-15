package com.comraid.android.internal

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.net.toUri
import com.comraid.android.ComRaid
import com.comraid.android.internal.diagnostics.Operations
import org.json.JSONObject

/**
 * Activity trampoline for remote notification body/action taps (targetSdk ≥ 31 safe).
 * Records opened ACK, surfaces the open (including `deepLink`) to listeners, then
 * brings the host launch activity forward. Never fires [Intent.ACTION_VIEW].
 */
public class ComraidNotificationOpenActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    EntryGuard.run(this, Operations.ENTRY_OPEN) { handle(intent) }
    finish()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    EntryGuard.run(this, Operations.ENTRY_OPEN) { handle(intent) }
    finish()
  }

  private fun handle(intent: Intent?) {
    if (intent == null) return
    val data = dataFromIntent(intent) ?: return
    val actionId = intent.getStringExtra(EXTRA_ACTION_ID)?.takeIf { it.isNotBlank() }
    // Prefer the configured runtime queue; ackContext covers opens before configure().
    ComRaid.handleNotificationOpen(data, actionId, coldStart = false, ackContext = this)
    // A pushed right-side countdown is tracked so it can rest at 00:00; a tap forgets it.
    data["cr_delivery_id"]?.let { ShownStore(this).remove(it) }
    if (intent.hasExtra(EXTRA_REMOVE_ID)) {
      NotificationOptions.cancel(this, intent.getStringExtra(EXTRA_REMOVE_TAG), intent.getIntExtra(EXTRA_REMOVE_ID, 0))
    }
    launchApp(this, data)
  }

  public companion object {
    public const val EXTRA_ACTION_ID: String = "com.comraid.open.action_id"
    public const val EXTRA_DATA_JSON: String = "com.comraid.open.data_json"
    internal const val EXTRA_REMOVE_ID = "com.comraid.open.remove_id"
    internal const val EXTRA_REMOVE_TAG = "com.comraid.open.remove_tag"

    public fun contentIntent(context: Context, payload: Map<String, String>, actionId: String? = null): Intent {
      val deliveryId = payload["cr_delivery_id"] ?: "comraid-remote"
      val uri = if (actionId.isNullOrBlank()) {
        PushPayload.contentOpenUri(deliveryId, payload).toUri()
      } else {
        "comraid://action/$deliveryId/$actionId".toUri()
      }
      return Intent(context, ComraidNotificationOpenActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        setData(uri)
        putExtra(EXTRA_DATA_JSON, PushPayload.toJsonObject(payload).toString())
        if (!actionId.isNullOrBlank()) {
          putExtra(EXTRA_ACTION_ID, actionId)
        }
        PushPayload.openIntentExtras(payload).forEach { (k, v) -> putExtra(k, v) }
      }
    }

    public fun dataFromIntent(intent: Intent): Map<String, String>? {
      val raw = intent.getStringExtra(EXTRA_DATA_JSON)
      if (!raw.isNullOrBlank()) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return buildMap {
          obj.keys().forEach { key -> put(key, obj.optString(key)) }
        }
      }
      // System-tray / launcher: cr_* (and sender) extras on the launch intent.
      val extras = intent.extras ?: return null
      val mapped = buildMap<String, String?> {
        extras.keySet().forEach { key ->
          put(key, extras.getString(key))
        }
      }
      val restored = PushPayload.fromIntentExtras(mapped)
      if (restored["cr_delivery_id"].isNullOrBlank()) return null
      return restored
    }

    public fun launchApp(context: Context, data: Map<String, String>) {
      when (val target = HostOpenLaunch.resolve(data)) {
        is HostOpenLaunch.Target.PackageLauncher -> {
          val launcher = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply {
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
              target.extras.forEach { (k, v) -> putExtra(k, v) }
            } ?: return
          runCatching { context.startActivity(launcher) }
        }
      }
    }
  }
}
