package com.comraid.android.internal

import android.content.Context
import android.util.AtomicFile
import com.comraid.android.internal.diagnostics.FakeReporter
import com.comraid.android.internal.diagnostics.Operations
import java.io.File
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class EncryptedSubscriptionStoreTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val path = File(context.noBackupFilesDir, "store-test.bin")
  private val reporter = FakeReporter()

  /** Reversible stand-in for the Keystore, with switches for each way it can fail. */
  private class FakeCipher : SubscriptionCipher {
    var readError: Exception? = null
    var writeFailures = 0
    var resets = 0

    override fun encrypt(plain: ByteArray): ByteArray {
      if (writeFailures > 0) {
        writeFailures--
        throw KeyStoreException("write")
      }
      return plain.reversedArray()
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
      readError?.let { throw it }
      return sealed.reversedArray()
    }

    override fun reset() {
      resets++
    }
  }

  private val cipher = FakeCipher()

  private fun store() = EncryptedSubscriptionStore(AtomicFile(path), cipher, reporter)

  @Before fun clean() {
    path.delete()
  }

  @Test fun valuesSurviveANewProcessAndAreNotWrittenAsPlainText() {
    store().apply {
      save("sub-1", "cred-1")
      setExternalUserId("user-1")
    }

    val reopened = store()
    assertEquals("sub-1", reopened.subscriptionId)
    assertEquals("cred-1", reopened.credential)
    assertEquals("user-1", reopened.externalUserId)
    assertFalse(path.readText().contains("cred-1"))
    assertTrue(reporter.events.isEmpty())
  }

  @Test fun saveWithoutACredentialKeepsTheOldOne() {
    val store = store()
    store.save("sub-1", "cred-1")
    store.save("sub-1", null)
    assertEquals("cred-1", store().credential)
  }

  @Test fun clearRemovesTheFile() {
    val store = store()
    store.save("sub-1", "cred-1")
    store.clear()
    assertNull(store.subscriptionId)
    assertFalse(path.exists())
  }

  @Test fun dataThatCanNeverBeReadIsDeletedAndReportedOnce() {
    store().save("sub-1", "cred-1")
    cipher.readError = AEADBadTagException()

    val store = store()

    assertNull(store.subscriptionId)
    assertNull(store.credential)
    assertFalse(path.exists())
    assertEquals(1, cipher.resets)
    assertEquals(listOf("storage_recovery:ok"), reporter.summary(Operations.STORAGE_RECOVERY))
  }

  @Test fun aTemporaryReadErrorDeletesNothingAndIsRetried() {
    store().save("sub-1", "cred-1")
    cipher.readError = KeyStoreException("busy")
    val store = store()

    assertNull(store.subscriptionId)
    store.setExternalUserId("user-1")
    cipher.readError = null

    assertEquals("sub-1", store.subscriptionId)
    assertEquals(0, cipher.resets)
  }

  @Test fun aFailedWriteIsRetriedWithAFreshKey() {
    cipher.writeFailures = 1

    store().save("sub-1", "cred-1")

    assertEquals("sub-1", store().subscriptionId)
    assertEquals(1, cipher.resets)
    assertEquals(listOf("storage_recovery:ok"), reporter.summary(Operations.STORAGE_RECOVERY))
  }

  @Test fun whenWritingKeepsFailingValuesStayInMemoryAndNoOldDataRemains() {
    val store = store()
    store.save("sub-1", "cred-1")
    cipher.writeFailures = 2

    store.save("sub-2", "cred-2")

    assertEquals("sub-2", store.subscriptionId)
    assertFalse(path.exists())
    assertEquals(listOf("storage_recovery:storage"), reporter.summary(Operations.STORAGE_RECOVERY))
  }

  @Test fun setExternalUserIdWhileStorageIsUnreadableIsReportedAndKeepsData() {
    val store = store()
    store.save("sub-1", "cred-1")
    cipher.readError = KeyStoreException("temporarily unavailable")
    val unreadable = store()

    unreadable.setExternalUserId("user-1")
    cipher.readError = null

    assertEquals(listOf("storage_recovery:storage"), reporter.summary(Operations.STORAGE_RECOVERY))
    assertEquals("sub-1", store().subscriptionId)
    assertNull(store().externalUserId)
  }

  @Test fun aMissingKeyResetsAndRegistersAgain() {
    store().save("sub-1", "cred-1")
    cipher.readError = MissingKeyException()

    val store = store()

    assertNull(store.subscriptionId)
    assertEquals(1, cipher.resets)
  }
}
