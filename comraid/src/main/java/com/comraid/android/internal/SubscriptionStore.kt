package com.comraid.android.internal

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.AtomicFile
import android.util.Log
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.internal.diagnostics.ErrorClassifier
import com.comraid.android.internal.diagnostics.Operations
import java.io.File
import java.io.FileNotFoundException
import javax.crypto.AEADBadTagException
import org.json.JSONException
import org.json.JSONObject

internal interface SubscriptionStore {
  val subscriptionId: String?
  val credential: String?
  val externalUserId: String?
  fun save(subscriptionId: String, credential: String?)
  fun setExternalUserId(externalUserId: String?)
  fun clear()
}

/**
 * Keeps the Subscription in one encrypted file in the no-backup folder, so Android never copies it to
 * another device. Storage problems never reach the host app:
 *
 * - Data that can never be read again (wrong or lost key, damaged file) is deleted and the device
 *   registers again.
 * - Any other read error is treated as temporary: nothing is deleted and the next access retries.
 * - If a write still fails after a fresh key, values are kept in memory for this process only.
 */
internal class EncryptedSubscriptionStore(
  private val file: AtomicFile,
  private val cipher: SubscriptionCipher,
  private val reporter: DiagnosticsReporter = DiagnosticsReporter.NONE
) : SubscriptionStore {

  private data class Values(val subscriptionId: String? = null, val credential: String? = null, val externalUserId: String? = null)

  // Null until the file has been read, or after a temporary read error.
  private var cached: Values? = null

  override val subscriptionId: String?
    @Synchronized get() = load()?.subscriptionId

  override val credential: String?
    @Synchronized get() = load()?.credential

  override val externalUserId: String?
    @Synchronized get() = load()?.externalUserId

  @Synchronized
  override fun save(subscriptionId: String, credential: String?) {
    val current = load() ?: Values()
    persist(current.copy(subscriptionId = subscriptionId, credential = credential ?: current.credential))
  }

  @Synchronized
  override fun setExternalUserId(externalUserId: String?) {
    // Writing over a file that is only temporarily unreadable would lose the Subscription.
    val current = load()
    if (current == null) {
      reporter.failure(Operations.STORAGE_RECOVERY, ErrorClassifier.STORAGE)
      return
    }
    persist(current.copy(externalUserId = externalUserId))
  }

  @Synchronized
  override fun clear() {
    file.delete()
    cached = Values()
  }

  private fun load(): Values? {
    cached?.let { return it }
    return try {
      decode(cipher.decrypt(file.readFully())).also { cached = it }
    } catch (e: FileNotFoundException) {
      Values().also { cached = it }
    } catch (e: Exception) {
      if (isUnrecoverable(e)) {
        warn("Stored subscription cannot be read; resetting", e)
        reset()
        reportRecovery()
        Values().also { cached = it }
      } else {
        warn("Subscription storage is unavailable; will retry", e)
        null
      }
    }
  }

  private fun persist(values: Values) {
    cached = values
    if (runCatching { write(values) }.isSuccess) return
    reset()
    runCatching { write(values) }
      .onSuccess { reporter.success(Operations.STORAGE_RECOVERY) }
      .onFailure {
        // Never leave older values behind for the next process to read.
        file.delete()
        warn("Subscription could not be stored; keeping it in memory", it)
        reporter.failure(Operations.STORAGE_RECOVERY, ErrorClassifier.STORAGE)
      }
  }

  private fun write(values: Values) {
    val bytes = cipher.encrypt(encode(values))
    val out = file.startWrite()
    try {
      out.write(bytes)
      file.finishWrite(out)
    } catch (e: Exception) {
      file.failWrite(out)
      throw e
    }
  }

  private fun reset() {
    file.delete()
    runCatching { cipher.reset() }
  }

  private fun reportRecovery() {
    runCatching { cipher.encrypt(ByteArray(0)) }
      .onSuccess { reporter.success(Operations.STORAGE_RECOVERY) }
      .onFailure { reporter.failure(Operations.STORAGE_RECOVERY, ErrorClassifier.STORAGE) }
  }

  private fun encode(values: Values): ByteArray = JSONObject()
    .putOpt(KEY_ID, values.subscriptionId)
    .putOpt(KEY_CREDENTIAL, values.credential)
    .putOpt(KEY_EXTERNAL_USER_ID, values.externalUserId)
    .toString()
    .toByteArray(Charsets.UTF_8)

  private fun decode(bytes: ByteArray): Values {
    val json = JSONObject(String(bytes, Charsets.UTF_8))
    fun text(key: String): String? = if (json.has(key)) json.getString(key) else null
    return Values(text(KEY_ID), text(KEY_CREDENTIAL), text(KEY_EXTERNAL_USER_ID))
  }

  private fun isUnrecoverable(error: Exception): Boolean = error is AEADBadTagException ||
    error is KeyPermanentlyInvalidatedException ||
    error is MissingKeyException ||
    error is JSONException ||
    error is IllegalArgumentException

  private fun warn(message: String, error: Throwable) {
    // Log only the exception type, never values that could contain secrets.
    runCatching { Log.w(TAG, "$message (${error.javaClass.simpleName})") }
  }

  internal companion object {
    private const val KEY_ID = "subscription_id"
    private const val KEY_CREDENTIAL = "subscription_credential"
    private const val KEY_EXTERNAL_USER_ID = "external_user_id"
    private const val FILE_NAME = "comraid_subscription.bin"
    private const val TAG = "ComRaid"

    private var shared: Pair<Context, SubscriptionStore>? = null

    /** One store per process, so every caller sees the same values. */
    @Synchronized
    fun forContext(context: Context): SubscriptionStore {
      val app = context.applicationContext
      shared?.let { (owner, store) -> if (owner === app) return store }
      val store = EncryptedSubscriptionStore(
        file = AtomicFile(File(app.noBackupFilesDir, FILE_NAME)),
        cipher = KeystoreCipher(),
        reporter = Diag.forContext(app)
      )
      shared = app to store
      return store
    }
  }
}
