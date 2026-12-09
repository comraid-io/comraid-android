package com.comraid.android.internal

import android.content.Context
import com.comraid.android.internal.diagnostics.Diag

internal data class BackgroundAckHelpers(
  val queue: AckQueue,
  val configuration: com.comraid.android.ComRaidConfiguration,
) {
  companion object {
    fun from(context: Context): BackgroundAckHelpers? {
      val appContext = context.applicationContext
      val configuration = SdkConfigStore(appContext).load() ?: return null
      val transport = UrlConnectionHttpTransport(configuration.apiBaseUrl)
      val queue = AckQueue(
        apiBaseUrl = configuration.apiBaseUrl,
        store = SharedPreferencesAckQueueStore(appContext),
        transport = transport,
        flushScheduler = WorkManagerAckFlushScheduler(appContext),
        reporter = Diag.forContext(appContext),
      )
      return BackgroundAckHelpers(queue = queue, configuration = configuration)
    }
  }
}
