/*
 *  Copyright (C) 2004-2025 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package net.jami.android.backup

import android.content.Context
import android.util.AtomicFile
import net.jami.model.settings.SettingsKeys
import net.jami.services.ClientSettingsStore
import org.json.JSONObject
import org.json.JSONTokener
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * The settings half of a device-to-device transfer.
 *
 * This is where the port of the reference client's backup had to diverge, and the reason is
 * storage, not policy. `cx.ring.backup.PortableSettingsBackup` snapshots an allowlist of keys out
 * of two `SharedPreferences` files. jami-kmp has no equivalent: its client settings are JSON
 * documents under the `KMP.*` keys of [ClientSettingsStore], which on Android is SQLDelight — so
 * they live in the `database` domain, which [AccountDataBackup] does not and should not carry.
 *
 * So the storage is different and the discipline is copied exactly:
 *
 * - **An allowlist, not a dump.** Only the seven `KMP.Settings.*` documents move. `KMP.Meta` is
 *   schema bookkeeping for the receiving install to write itself, and `KMP.Drafts` is unsent
 *   message text — neither belongs in a transfer.
 * - **Validated on the way in and on the way out**, against a size cap and the allowlist, so a
 *   malformed or hostile payload is rejected before it can reach the store.
 * - **Staged, then published.** Nothing touches the live store until the whole transfer has
 *   arrived intact.
 */
internal object ClientSettingsBackup {
    const val RELATIVE_PATH = "backup/client-settings.json"
    const val MAX_BYTES = 256 * 1024
    private const val VERSION = 1
    private val accountId = Regex("[0-9a-fA-F]{1,16}")

    /** The settings documents that describe preferences, and so are worth moving. */
    private val settingKeys = setOf(
        SettingsKeys.UI,
        SettingsKeys.PRIVACY,
        SettingsKeys.PRESENCE,
        SettingsKeys.NOTIFICATIONS,
        SettingsKeys.CALLS,
        SettingsKeys.FILE_TRANSFER,
        SettingsKeys.CONVERSATIONS,
    )

    /**
     * The accounts to snapshot, read from the daemon's own directory layout rather than from the
     * daemon: during a transfer it is stopped, and `filesDir/<accountId>` is the same evidence it
     * would give.
     */
    fun accountIds(context: Context): List<String> =
        (context.filesDir.listFiles() ?: emptyArray())
            .filter { it.isDirectory && accountId.matches(it.name) }
            .map { it.name }
            .sorted()

    fun snapshot(context: Context, store: ClientSettingsStore): ByteArray {
        val accounts = JSONObject()
        for (id in accountIds(context)) {
            val stored = store.all(id).filterKeys { it in settingKeys }
            if (stored.isEmpty()) continue
            val document = JSONObject()
            for ((key, value) in stored) document.put(key, value)
            accounts.put(id, document)
        }
        return JSONObject().put("version", VERSION).put("accounts", accounts)
            .toString().toByteArray(Charsets.UTF_8).also { validate(it) }
    }

    fun validate(bytes: ByteArray): JSONObject {
        require(bytes.size <= MAX_BYTES) { "Settings snapshot is too large" }
        val parser = JSONTokener(bytes.toString(Charsets.UTF_8))
        val snapshot = parser.nextValue() as? JSONObject
            ?: throw IllegalArgumentException("Invalid settings snapshot")
        require(parser.nextClean() == '\u0000') { "Trailing data in settings snapshot" }
        require(snapshot.keys().asSequence().toSet() == setOf("version", "accounts"))
        require(snapshot.get("version") == VERSION) { "Unsupported settings snapshot version" }
        val accounts = snapshot.getJSONObject("accounts")
        for (id in accounts.keys()) {
            require(accountId.matches(id)) { "Unsupported account in settings snapshot" }
            val document = accounts.get(id)
            require(document is JSONObject) { "Unsupported account settings" }
            for (key in document.keys()) {
                require(key in settingKeys) { "Unsupported setting" }
                val value = document.get(key)
                require(value is String) { "Unsupported setting value" }
                // Each value is itself a JSON document; reject anything that is not one, so the
                // store never holds something the repositories cannot parse.
                val valueParser = JSONTokener(value)
                require(valueParser.nextValue() is JSONObject) { "Unsupported setting document" }
                require(valueParser.nextClean() == '\u0000') { "Trailing data in setting document" }
            }
        }
        return snapshot
    }

    fun stage(context: Context, input: InputStream, size: Long) {
        require(size in 1..MAX_BYTES.toLong()) { "Invalid settings snapshot size" }
        val bytes = ByteArray(size.toInt())
        DataInputStream(input).readFully(bytes)
        validate(bytes)
        write(staged(context), bytes)
    }

    fun finishRestore(context: Context) {
        val staged = staged(context)
        val bytes = read(staged) ?: return
        validate(bytes)
        write(pending(context), bytes)
        staged.delete()
    }

    fun applyPending(context: Context, store: ClientSettingsStore): Boolean {
        val pending = pending(context)
        val bytes = read(pending) ?: return false
        val accounts = validate(bytes).getJSONObject("accounts")
        for (id in accounts.keys()) {
            val document = accounts.getJSONObject(id)
            for (key in document.keys()) store.put(id, key, document.getString(key))
        }
        pending.delete()
        return true
    }

    fun hasPending(context: Context): Boolean = pending(context).baseFile.exists()

    fun discardStaged(context: Context) = staged(context).delete()

    private fun staged(context: Context) =
        AtomicFile(File(context.noBackupFilesDir, "restore/settings-staged.json"))

    private fun pending(context: Context) =
        AtomicFile(File(context.noBackupFilesDir, "restore/settings-pending.json"))

    private fun read(file: AtomicFile): ByteArray? {
        return try {
            file.openRead().use { input ->
                require(input.channel.size() <= MAX_BYTES) { "Settings snapshot is too large" }
                val bytes = input.readBytes()
                require(bytes.size <= MAX_BYTES) { "Settings snapshot is too large" }
                bytes
            }
        } catch (_: java.io.FileNotFoundException) {
            null
        }
    }

    private fun write(file: AtomicFile, bytes: ByteArray) {
        file.baseFile.parentFile?.let { directory ->
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Unable to stage settings")
        }
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (exception: Exception) {
            file.failWrite(output)
            throw exception
        }
    }
}
