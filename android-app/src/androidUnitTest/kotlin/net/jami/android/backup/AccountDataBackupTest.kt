package net.jami.android.backup

import android.app.Application
import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * The rules that decide what may leave this device, and what a restore is allowed to write.
 *
 * These are the parts of the backup port worth testing without hardware: everything here is a
 * decision about a path or a byte count, and every one of them is a decision that, made wrongly,
 * either leaks a device identity or lets a hostile payload write outside the account directories.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AccountDataBackupTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun theDeviceKeyAndCertificateAreNeverExported() {
        // Directly under an account directory: these identify *this* device to the account, so the
        // receiving device has to generate its own rather than inherit them.
        assertTrue(AccountDataBackup.isDeviceCredential("abc123/ring_device.key"))
        assertTrue(AccountDataBackup.isDeviceCredential("abc123/ring_device.crt"))
    }

    @Test
    fun onlyTheTopLevelDeviceCredentialsAreExcluded() {
        // The exclusion is positional on purpose. A file of the same name nested deeper is not the
        // account's device credential, and excluding it would silently drop real data.
        assertFalse(AccountDataBackup.isDeviceCredential("abc123/devices/ring_device.key"))
        assertFalse(AccountDataBackup.isDeviceCredential("ring_device.key"))
        assertFalse(AccountDataBackup.isDeviceCredential("abc123/ring_device.key.bak"))
        assertFalse(AccountDataBackup.isDeviceCredential("abc123/archive.gz"))
    }

    @Test
    fun aRestoreMayOnlyWriteIntoAnAccountOrTheConfigDirectory() {
        val account = File(context.filesDir, "a1b2").also { it.mkdirs() }
        val config = context.getDir("config", Context.MODE_PRIVATE)

        assertEquals("files/a1b2/archive.gz", AccountDataBackup.restorePath(context, File(account, "archive.gz")))
        assertEquals("config/dring.yml", AccountDataBackup.restorePath(context, File(config, "dring.yml")))
    }

    @Test
    fun aRestoreCannotEscapeOrTargetSomethingThatIsNotAnAccount() {
        val rejected = listOf(
            // Traversal out of the account root.
            File(context.filesDir, "a1b2/../../evil"),
            // filesDir itself holds plenty that is not an account: a directory whose name is not
            // an account id must not be writable by a transfer.
            File(context.filesDir, "conversations/photo.jpg"),
            File(context.filesDir, "cacert.pem"),
            // The device credentials must not come back in either.
            File(context.filesDir, "a1b2/ring_device.key"),
            // Somewhere else entirely.
            File(context.cacheDir, "whatever"),
        )
        for (destination in rejected) {
            assertNull("should have been rejected: $destination", AccountDataBackup.restorePath(context, destination))
        }
    }

    @Test
    fun aMarkerRoundTripsAndCarriesTheFileCount() {
        val marker = AccountDataBackup.marker(6)
        assertEquals(6, AccountDataBackup.readMarker(ByteArrayInputStream(marker), marker.size.toLong()))
    }

    @Test
    fun aMalformedMarkerIsRejected() {
        val rejected = listOf(
            """{"version":1}""",                        // missing the count
            """{"files":2}""",                          // missing the version
            """{"version":2,"files":2}""",              // a version this build does not know
            """{"version":1,"files":2,"extra":1}""",    // an unexpected key
            """{"version":1,"files":-1}""",             // a negative count
            """{"version":1,"files":"2"}""",            // the count as a string
            """{"version":1,"files":2}trailing""",      // trailing data after the document
            """not json at all""",
        )
        for (value in rejected) {
            val bytes = value.toByteArray()
            val threw = try {
                AccountDataBackup.readMarker(ByteArrayInputStream(bytes), bytes.size.toLong())
                false
            } catch (_: Exception) {
                true
            }
            assertTrue("should have been rejected: $value", threw)
        }
    }

    @Test
    fun aTransferCarriesAccountsAndConfigButNotOtherAppData() {
        File(context.filesDir, "a1b2").mkdirs()
        File(context.filesDir, "a1b2/archive.gz").writeBytes(byteArrayOf(1, 2, 3))
        File(context.filesDir, "a1b2/ring_device.key").writeBytes(byteArrayOf(9))
        File(context.getDir("config", Context.MODE_PRIVATE), "dring.yml").writeBytes(byteArrayOf(4))
        // Not an account: app data that has no business in a transfer.
        File(context.filesDir, "conversations").mkdirs()
        File(context.filesDir, "conversations/photo.jpg").writeBytes(byteArrayOf(5))

        val carried = AccountDataBackup.transferFiles(context)
            .map { it.absolutePath.removePrefix(context.applicationInfo.dataDir) }
            .toSet()

        assertTrue(carried.any { it.endsWith("a1b2/archive.gz") })
        assertTrue(carried.any { it.endsWith("dring.yml") })
        assertFalse("the device key must not be carried", carried.any { it.endsWith("ring_device.key") })
        assertFalse("unrelated app data must not be carried", carried.any { it.endsWith("photo.jpg") })
    }

    @Test
    fun anIncompleteTransferIsDiscardedRatherThanPublished() {
        val bytes = byteArrayOf(1, 2, 3)
        AccountDataBackup.stage(context, "files/a1b2/archive.gz", ByteArrayInputStream(bytes), bytes.size.toLong())

        // The sender said two files; one arrived. Publishing that would leave a half-moved account.
        val threw = try {
            AccountDataBackup.finishRestore(context, 2); false
        } catch (_: Exception) {
            true
        }
        assertTrue("a short transfer must not publish", threw)
        assertFalse(AccountDataBackup.hasPending(context))
    }

    @Test
    fun aCompleteTransferIsPublishedAndThenApplied() {
        val bytes = byteArrayOf(1, 2, 3)
        AccountDataBackup.stage(context, "files/a1b2/archive.gz", ByteArrayInputStream(bytes), bytes.size.toLong())
        AccountDataBackup.finishRestore(context, 1)
        assertTrue(AccountDataBackup.hasPending(context))

        AccountDataBackup.applyPending(context)
        assertFalse(AccountDataBackup.hasPending(context))
        assertTrue(File(context.filesDir, "a1b2/archive.gz").readBytes().contentEquals(bytes))
    }

    @Test
    fun aTruncatedFileIsRejectedRatherThanStoredShort() {
        val threw = try {
            // Claims four bytes, delivers one.
            AccountDataBackup.stage(context, "files/a1b2/archive.gz", ByteArrayInputStream(byteArrayOf(1)), 4)
            false
        } catch (_: Exception) {
            true
        }
        assertTrue("a truncated entry must be rejected", threw)
    }

    @Test
    fun onlyALocalDeviceTransferCounts() {
        val deviceToDevice = 2    // BackupAgent.FLAG_DEVICE_TO_DEVICE_TRANSFER
        val clientEncrypted = 1   // BackupAgent.FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED
        val crossPlatformIos = 8  // BackupAgent.FLAG_CROSS_PLATFORM_DATA_TRANSFER_IOS

        assertTrue(JamiBackupAgent.isDeviceTransfer(deviceToDevice))
        // No flags at all is a cloud backup, not a transfer.
        assertFalse(JamiBackupAgent.isDeviceTransfer(0))
        assertFalse(JamiBackupAgent.isDeviceTransfer(clientEncrypted))
        // An iOS transfer sets the device-to-device bit too, and must still be refused: the far
        // side cannot register a Jami device.
        assertFalse(JamiBackupAgent.isDeviceTransfer(deviceToDevice or crossPlatformIos))
        assertFalse(JamiBackupAgent.isDeviceTransfer(crossPlatformIos))
    }
}
