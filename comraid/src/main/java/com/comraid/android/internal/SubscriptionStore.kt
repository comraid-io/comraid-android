package com.comraid.android.internal

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.comraid.android.internal.diagnostics.Diag
import com.comraid.android.internal.diagnostics.DiagnosticsReporter
import com.comraid.android.internal.diagnostics.ErrorClassifier
import com.comraid.android.internal.diagnostics.Operations
import java.security.KeyStore

internal interface SubscriptionStore {
  val subscriptionId: String?
  val credential: String?
  val externalUserId: String?
  fun save(subscriptionId: String, credential: String?)
  fun setExternalUserId(externalUserId: String?)
  fun clear()
}

internal class SharedPreferencesSubscriptionStore internal constructor(
  private val preferencesFactory: () -> SharedPreferences,
  private val recover: () -> Unit,
  private val reporter: DiagnosticsReporter = DiagnosticsReporter.NONE,
) : SubscriptionStore {
  constructor(context: Context) : this(
    preferencesFactory = { createSecurePreferences(context) },
    recover = { deleteBrokenStorage(context) },
    reporter = Diag.forContext(context),
  )

  // A corrupted/invalidated Keystore master key or unreadable prefs file must never crash the
  // host app. On failure we wipe the broken storage and start clean (the stored subscription is
  // lost and the SDK registers a new one); if that fails too we stay in memory for this process.
  @Volatile
  private var delegate: SubscriptionStore = open(recoverFirst = false)

  override val subscriptionId: String?
    get() = guarded { it.subscriptionId }

  override val credential: String?
    get() = guarded { it.credential }

  override val externalUserId: String?
    get() = guarded { it.externalUserId }

  @Synchronized
  override fun save(subscriptionId: String, credential: String?) {
    guarded { it.save(subscriptionId, credential) }
  }

  @Synchronized
  override fun setExternalUserId(externalUserId: String?) {
    guarded { it.setExternalUserId(externalUserId) }
  }

  @Synchronized
  override fun clear() {
    guarded { it.clear() }
  }

  private fun <T> guarded(block: (SubscriptionStore) -> T): T {
    val current = delegate
    return try {
      block(current)
    } catch (e: Exception) {
      if (current is MemoryStore) throw e
      warn("Secure subscription storage failed while accessing; resetting", e)
      val fresh = synchronized(this) {
        if (delegate === current) delegate = open(recoverFirst = true)
        delegate
      }
      block(fresh)
    }
  }

  // A healthy open is not an operation. Each corruption episode is: success when a durable store
  // was recreated, failure when only the in-memory fallback is left.
  private fun open(recoverFirst: Boolean): SubscriptionStore {
    if (recoverFirst) runCatching { recover() }
    try {
      return PrefsStore(preferencesFactory()).also {
        it.probe()
        if (recoverFirst) reporter.success(Operations.STORAGE_RECOVERY)
      }
    } catch (e: Exception) {
      warn("Secure subscription storage unavailable; resetting", e)
    }
    runCatching { recover() }
    return try {
      PrefsStore(preferencesFactory()).also {
        it.probe()
        reporter.success(Operations.STORAGE_RECOVERY)
      }
    } catch (e: Exception) {
      warn("Secure subscription storage could not be recreated; using in-memory store", e)
      reporter.failure(Operations.STORAGE_RECOVERY, ErrorClassifier.STORAGE)
      MemoryStore()
    }
  }

  private fun warn(message: String, error: Throwable) {
    // Log only the exception type, never values that could contain secrets.
    runCatching { Log.w(TAG, "$message (${error.javaClass.simpleName})") }
  }

  private class PrefsStore(private val preferences: SharedPreferences) : SubscriptionStore {
    fun probe() {
      preferences.getString(KEY_ID, null)
      preferences.getString(KEY_CREDENTIAL, null)
    }

    override val subscriptionId: String?
      get() = preferences.getString(KEY_ID, null)

    override val credential: String?
      get() = preferences.getString(KEY_CREDENTIAL, null)

    override val externalUserId: String?
      get() = preferences.getString(KEY_EXTERNAL_USER_ID, null)

    override fun save(subscriptionId: String, credential: String?) {
      preferences.edit {
        putString(KEY_ID, subscriptionId)
        if (credential != null) {
          putString(KEY_CREDENTIAL, credential)
        }
      }
    }

    override fun setExternalUserId(externalUserId: String?) {
      preferences.edit {
        if (externalUserId == null) {
          remove(KEY_EXTERNAL_USER_ID)
        } else {
          putString(KEY_EXTERNAL_USER_ID, externalUserId)
        }
      }
    }

    override fun clear() {
      preferences.edit { clear() }
    }
  }

  private class MemoryStore : SubscriptionStore {
    @Volatile private var id: String? = null
    @Volatile private var cred: String? = null
    @Volatile private var external: String? = null

    override val subscriptionId: String? get() = id
    override val credential: String? get() = cred
    override val externalUserId: String? get() = external

    override fun save(subscriptionId: String, credential: String?) {
      id = subscriptionId
      if (credential != null) cred = credential
    }

    override fun setExternalUserId(externalUserId: String?) {
      external = externalUserId
    }

    override fun clear() {
      id = null
      cred = null
      external = null
    }
  }

  private companion object {
    const val KEY_ID = "subscription_id"
    const val KEY_CREDENTIAL = "subscription_credential"
    const val KEY_EXTERNAL_USER_ID = "external_user_id"
    const val FILE_NAME = "comraid.subscription.secure"
    const val TAG = "ComRaid"
    const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"

    fun deleteBrokenStorage(context: Context) {
      runCatching { context.deleteSharedPreferences(FILE_NAME) }
      runCatching {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
        keyStore.load(null)
        keyStore.deleteEntry(MASTER_KEY_ALIAS)
      }
    }

    fun createSecurePreferences(context: Context): SharedPreferences {
      // security-crypto 1.0.0 (stable). MasterKey lives only in 1.1.0-alpha*.
      val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
      return EncryptedSharedPreferences.create(
        FILE_NAME,
        masterKeyAlias,
        context,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
      )
    }
  }
}
