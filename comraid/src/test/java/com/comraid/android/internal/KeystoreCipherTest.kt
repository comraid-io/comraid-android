package com.comraid.android.internal

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStore
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import org.junit.Assert.fail
import org.junit.Test

class KeystoreCipherTest {
  /** A Keystore that lists the alias but cannot hand out the key. */
  private class BrokenKeyStore : KeyStoreSpi() {
    override fun engineGetKey(alias: String?, password: CharArray?): Key? = null
    override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
    override fun engineGetCertificate(alias: String?): Certificate? = null
    override fun engineGetCreationDate(alias: String?): Date? = null
    override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) = Unit
    override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
    override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
    override fun engineDeleteEntry(alias: String?) = Unit
    override fun engineAliases() = Collections.enumeration(listOf("alias"))
    override fun engineContainsAlias(alias: String?) = true
    override fun engineSize() = 1
    override fun engineIsKeyEntry(alias: String?) = true
    override fun engineIsCertificateEntry(alias: String?) = false
    override fun engineGetCertificateAlias(cert: Certificate?): String? = null
    override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
  }

  private class TestKeyStore : KeyStore(BrokenKeyStore(), java.security.Security.getProviders()[0], "test")

  @Test fun aliasWithUnloadableKeyIsAMissingKeyOnDecrypt() {
    val cipher = KeystoreCipher { TestKeyStore().apply { load(null) } }
    try {
      cipher.decrypt(ByteArray(40))
      fail("expected MissingKeyException")
    } catch (expected: MissingKeyException) {
    }
  }
}
