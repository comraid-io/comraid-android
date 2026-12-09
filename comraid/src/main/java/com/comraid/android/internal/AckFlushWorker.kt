package com.comraid.android.internal

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/** WorkManager entry point: flushes the durable ACK queue when the network is available. */
internal class AckFlushWorker(
  context: Context,
  params: WorkerParameters,
) : Worker(context, params) {
  override fun doWork(): Result {
    val helpers = BackgroundAckHelpers.from(applicationContext) ?: return Result.success()
    return try {
      helpers.queue.flush()
      resultAfterFlush(helpers.queue, runAttemptCount)
    } catch (_: Exception) {
      if (runAttemptCount < MAX_RUN_ATTEMPTS) Result.retry() else Result.success()
    }
  }

  internal companion object {
    /** Bounds WorkManager backoff retries; later enqueues / app launches re-drive the queue. */
    const val MAX_RUN_ATTEMPTS = 8

    /** Backed-off ACKs (5xx/429) stay queued, so ask WorkManager to run again with backoff. */
    fun resultAfterFlush(queue: AckQueue, runAttemptCount: Int): Result =
      if (queue.hasPending() && runAttemptCount < MAX_RUN_ATTEMPTS) Result.retry() else Result.success()
  }
}
