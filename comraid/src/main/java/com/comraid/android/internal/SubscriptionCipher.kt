package com.comraid.android.internal

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts what the Subscription store writes to disk. */
internal interface SubscriptionCipher {
  fun encrypt(plain: ByteArray): ByteArray
  fun decrypt(sealed: ByteArray): ByteArray

  /** Throws the key away; the next [encrypt] makes a new one. */
  fun reset()
}

/** The key needed to read existing data is gone. */
internal class MissingKeyException : Exception("encryption key is missing")

/**
 * AES-256-GCM with a key that is generated on the device and never leaves the Android Keystore.
 * Output layout: 12-byte IV, then ciphertext and tag.
 */
internal class KeystoreCipher(private val openKeyStore: () -> KeyStore = { KeyStore.getInstance(PROVIDER).apply { load(null) } }) :
  SubscriptionCipher {

  override fun encrypt(plain: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
    return cipher.iv + cipher.doFinal(plain)
  }

  override fun decrypt(sealed: ByteArray): ByteArray {
    require(sealed.size > IV_BYTES) { "stored data is too short" }
    val key = existingKey() ?: throw MissingKeyException()
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
    return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
  }

  override fun reset() {
    keyStore().deleteEntry(ALIAS)
  }

  private fun keyStore(): KeyStore = openKeyStore()

  /** Null only when there is no key. A key that exists but cannot be loaded throws [MissingKeyException]. */
  private fun existingKey(): SecretKey? {
    val keyStore = keyStore()
    if (!keyStore.containsAlias(ALIAS)) return null
    // An alias whose key cannot be loaded is as good as a lost key: the store resets and registers again.
    return keyStore.getKey(ALIAS, null) as SecretKey? ?: throw MissingKeyException()
  }

  private fun createKey(): SecretKey {
    val spec = KeyGenParameterSpec.Builder(
      ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
      .apply { init(spec) }
      .generateKey()
  }

  private companion object {
    const val PROVIDER = "AndroidKeyStore"
    const val ALIAS = "com.comraid.android.subscription_key"
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val IV_BYTES = 12
    const val TAG_BITS = 128
  }
}
