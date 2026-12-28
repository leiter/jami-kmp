package net.jami.android.backup

import android.app.Application
import android.content.Context
import net.jami.model.settings.SettingsKeys
import net.jami.services.ClientSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * What the settings half will and will not accept.
 *
 * The validation here is the whole defence: a transfer payload is attacker-controlled input in the
 * threat model that matters (a hostile device offering a transfer), and these settings end up in
 * the store that the repositories deserialize without further checking.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ClientSettingsBackupTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** An in-memory stand-in; the real one is SQLDelight and needs no exercise here. */
    private class FakeStore : ClientSettingsStore {
        val values = mutableMapOf<Pair<String, String>, String>()
        override fun all(accountId: String): Map<String, String> =
            values.filterKeys { it.first == accountId }.mapKeys { it.key.second }
        override fun get(accountId: String, key: String): String? = values[accountId to key]
        override fun put(accountId: String, key: String, value: String) { values[accountId to key] = value }
        override fun remove(accountId: String, key: String) { values.remove(accountId to key) }
        override fun clear(accountId: String) { values.keys.retainAll { it.first != accountId } }
    }

    private fun account(id: String) = File(context.filesDir, id).also { it.mkdirs() }

    @Test
    fun accountsAreReadFromTheDaemonsOwnDirectoryLayout() {
        account("a1b2")
        account("00ff")
        // Not an account id, so not an account.
        File(context.filesDir, "conversations").mkdirs()
        File(context.filesDir, "cacert.pem").writeBytes(byteArrayOf(1))

        assertEquals(listOf("00ff", "a1b2"), ClientSettingsBackup.accountIds(context))
    }

    @Test
    fun aSnapshotCarriesSettingsButNotDraftsOrSchemaBookkeeping() {
        account("a1b2")
        val store = FakeStore()
        store.put("a1b2", SettingsKeys.UI, """{"theme":"dark"}""")
        store.put("a1b2", SettingsKeys.CALLS, """{"ringtone":"default"}""")
        store.put("a1b2", SettingsKeys.DRAFTS, """{"text":"unsent and private"}""")
        store.put("a1b2", SettingsKeys.META, """{"schema":3}""")

        val snapshot = ClientSettingsBackup.snapshot(context, store).toString(Charsets.UTF_8)

        assertTrue(snapshot.contains("theme"))
        assertTrue(snapshot.contains("ringtone"))
        assertFalse("drafts are unsent message text and must not travel", snapshot.contains("unsent and private"))
        assertFalse("schema bookkeeping belongs to the receiving install", snapshot.contains("schema"))
    }

    @Test
    fun aSnapshotRoundTripsIntoTheStore() {
        account("a1b2")
        val source = FakeStore()
        source.put("a1b2", SettingsKeys.UI, """{"theme":"dark"}""")
        val bytes = ClientSettingsBackup.snapshot(context, source)

        ClientSettingsBackup.stage(context, ByteArrayInputStream(bytes), bytes.size.toLong())
        ClientSettingsBackup.finishRestore(context)
        assertTrue(ClientSettingsBackup.hasPending(context))

        val destination = FakeStore()
        assertTrue(ClientSettingsBackup.applyPending(context, destination))
        assertEquals("""{"theme":"dark"}""", destination.get("a1b2", SettingsKeys.UI))
        // Applied once only.
        assertFalse(ClientSettingsBackup.applyPending(context, destination))
    }

    @Test
    fun nothingIsAppliedUntilTheTransferIsFinished() {
        account("a1b2")
        val source = FakeStore()
        source.put("a1b2", SettingsKeys.UI, """{"theme":"dark"}""")
        val bytes = ClientSettingsBackup.snapshot(context, source)

        ClientSettingsBackup.stage(context, ByteArrayInputStream(bytes), bytes.size.toLong())
        // Staged, but finishRestore has not run: a transfer that dies here must leave no trace.
        val destination = FakeStore()
        assertFalse(ClientSettingsBackup.applyPending(context, destination))
        assertTrue(destination.values.isEmpty())
    }

    @Test
    fun aDiscardedStagingAreaCannotBePublished() {
        account("a1b2")
        val source = FakeStore()
        source.put("a1b2", SettingsKeys.UI, """{"theme":"dark"}""")
        val bytes = ClientSettingsBackup.snapshot(context, source)

        ClientSettingsBackup.stage(context, ByteArrayInputStream(bytes), bytes.size.toLong())
        ClientSettingsBackup.discardStaged(context)
        ClientSettingsBackup.finishRestore(context)

        assertFalse(ClientSettingsBackup.applyPending(context, FakeStore()))
    }

    @Test
    fun aHostilePayloadIsRejected() {
        val rejected = listOf(
            """{"version":1}""",                                             // missing accounts
            """{"version":2,"accounts":{}}""",                               // unknown version
            """{"version":1,"accounts":{},"extra":1}""",                     // unexpected key
            """{"version":1,"accounts":{"../etc":{}}}""",                    // traversal as an account id
            """{"version":1,"accounts":{"zzzz":{}}}""",                      // not a hex account id
            """{"version":1,"accounts":{"a1b2":{"KMP.Drafts":"{}"}}}""",     // a key off the allowlist
            """{"version":1,"accounts":{"a1b2":{"KMP.Settings.UI":1}}}""",   // value not a string
            """{"version":1,"accounts":{"a1b2":{"KMP.Settings.UI":"oops"}}}""", // value not a JSON document
            """{"version":1,"accounts":{"a1b2":{}}}trailing""",              // trailing data
            """[]""",                                                        // not an object
        )
        for (value in rejected) {
            val threw = try {
                ClientSettingsBackup.validate(value.toByteArray()); false
            } catch (_: Exception) {
                true
            }
            assertTrue("should have been rejected: $value", threw)
        }
    }

    @Test
    fun anOversizedPayloadIsRejectedBeforeItIsRead() {
        val threw = try {
            ClientSettingsBackup.stage(
                context, ByteArrayInputStream(byteArrayOf()), ClientSettingsBackup.MAX_BYTES + 1L
            )
            false
        } catch (_: Exception) {
            true
        }
        assertTrue("an oversized snapshot must be refused on its declared size", threw)
    }
}
