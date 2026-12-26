package com.comraid.android.internal

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.internal.diagnostics.Operations
import java.util.concurrent.TimeUnit

/**
 * Remembers that the server may still hold an old FCM token (a refresh failed, for example offline
 * or on a 5xx), so it is retried later instead of being lost. Plain SharedPreferences: the flag is
 * not sensitive and must be readable from a cold FCM process.
 */
internal class TokenRefreshState(private val preferences: SharedPreferences) {
  constructor(context: Context) : this(
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
  )

  val isDirty: Boolean
    get() = preferences.getBoolean(KEY_DIRTY, false)

  fun markDirty() {
    preferences.edit(commit = true) { putBoolean(KEY_DIRTY, true) }
  }

  fun clear() {
    preferences.edit(commit = true) { remove(KEY_DIRTY) }
  }

  internal companion object {
    const val PREFS = "comraid_token_refresh"
    const val KEY_DIRTY = "dirty"
  }
}

internal object TokenRefreshRetry {
  /**
   * Marks the token dirty, runs [refresh], and clears the mark on success. On failure the mark
   * stays and [scheduleRetry] is invoked. Returns whether the refresh succeeded.
   */
  fun attempt(
    state: TokenRefreshState,
    refresh: () -> Unit,
    scheduleRetry: () -> Unit,
    reporter: DiagnosticsReporter = DiagnosticsReporter.NONE
  ): Boolean {
    state.markDirty()
    return try {
      refresh()
      state.clear()
      reporter.success(Operations.TOKEN_REFRESH)
      true
    } catch (e: Exception) {
      // A scheduled retry means this is not the final outcome yet (the worker reports it). Only when
      // nothing could be scheduled does this attempt end the refresh for now.
      if (runCatching(scheduleRetry).isFailure) reporter.throwable(Operations.TOKEN_REFRESH, e)
      false
    }
  }
}

internal object TokenRefreshScheduler {
  const val UNIQUE_WORK_NAME = "comraid-token-refresh"

  fun schedule(context: Context) {
    val request = OneTimeWorkRequestBuilder<TokenRefreshWorker>()
      .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .build()
    WorkManager.getInstance(context.applicationContext)
      .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
  }
}

/** WorkManager entry point: re-sends the current FCM token when a refresh previously failed. */
internal class TokenRefreshWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
  override fun doWork(): Result {
    val state = TokenRefreshState(applicationContext)
    if (!state.isDirty) return Result.success()
    val reporter = Diag.forContext(applicationContext)
    var called = false
    return try {
      val configuration = SdkConfigStore(applicationContext).load() ?: return Result.success()
      val store = EncryptedSubscriptionStore.forContext(applicationContext)
      val id = store.subscriptionId
      val credential = store.credential
      if (!id.isNullOrBlank() && !credential.isNullOrBlank()) {
        val api = MobileApiClient(configuration.appId.trim(), UrlConnectionHttpTransport(configuration.apiBaseUrl))
        called = true
        val permission = NotificationPermission.read(applicationContext)
        api.replaceToken(
          id,
          credential,
          FcmTokenProvider().currentToken(),
          AndroidDeviceInfoProvider(applicationContext).collect(),
          permission
        )
        PermissionSyncStore(applicationContext).rememberSynced(permission)
      }
      // No Subscription yet: the next register() sends the current token anyway.
      state.clear()
      if (called) reporter.success(Operations.TOKEN_REFRESH)
      Result.success()
    } catch (e: Exception) {
      if (runAttemptCount < MAX_RUN_ATTEMPTS) {
        Result.retry()
      } else {
        // Retries are exhausted: this is the final failure.
        reporter.throwable(Operations.TOKEN_REFRESH, e)
        Result.success()
      }
    }
  }

  internal companion object {
    const val MAX_RUN_ATTEMPTS = 8
  }
}
