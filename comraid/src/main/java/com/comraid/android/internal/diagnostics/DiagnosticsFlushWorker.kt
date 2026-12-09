package com.comraid.android.internal.diagnostics

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

internal fun interface DiagnosticsFlushScheduler {
  fun schedule(delayMs: Long)
}

internal class WorkManagerDiagnosticsFlushScheduler(context: Context) : DiagnosticsFlushScheduler {
  private val appContext = context.applicationContext ?: context

  override fun schedule(delayMs: Long) {
    val request = OneTimeWorkRequestBuilder<DiagnosticsFlushWorker>()
      .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
      .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
      .build()
    WorkManager.getInstance(appContext).enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
  }

  internal companion object {
    const val UNIQUE_WORK_NAME = "comraid-diagnostics-flush"
  }
}

/** Modelled on AckFlushWorker: network-constrained, bounded WorkManager backoff. */
internal class DiagnosticsFlushWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
  override fun doWork(): Result {
    return try {
      val app = applicationContext
      val kv = PrefsDiagnosticsStore(app)
      val uploader = DiagnosticsUploader(
        settings = DiagnosticsSettings(kv),
        storage = DiagnosticsStorage(kv),
        endpointProvider = { DiagnosticsUploader.endpointFromConfig(app) },
      )
      resultFor(uploader.flush(), runAttemptCount)
    } catch (_: Throwable) {
      if (runAttemptCount < MAX_RUN_ATTEMPTS) Result.retry() else Result.success()
    }
  }

  internal companion object {
    const val MAX_RUN_ATTEMPTS = 6

    fun resultFor(status: FlushStatus, runAttemptCount: Int): Result =
      if (status == FlushStatus.RETRY_LATER && runAttemptCount < MAX_RUN_ATTEMPTS) Result.retry() else Result.success()
  }
}
