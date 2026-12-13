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
package net.jami.services

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import net.jami.utils.Log

/** One extension as the settings list shows it. */
data class ExtensionInfo(
    /** Root folder; the daemon's handle for the extension. */
    val rootPath: String,
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    /** A PNG next to the manifest's icon (the reference swaps `.svg` for `.png` too), if any. */
    val iconPath: String?,
    /** Switched on: in the daemon's list of loaded extensions. */
    val loaded: Boolean,
    /** Shipped inside the app (iOS) rather than installed from a file. */
    val bundled: Boolean,
)

/** One preference of an extension, as `preferences.json` / `accountpreferences.json` declare it. */
data class ExtensionPreference(
    val key: String,
    /** `EditText`, `Switch`, `CheckBox`, `List`, `DropDown`, … as in the reference. */
    val type: String,
    val title: String,
    val summary: String,
    val defaultValue: String,
    val value: String,
    val entries: List<String>,
    val entryValues: List<String>,
)

/** A chat handler of a loaded extension, and whether it is on in one conversation. */
data class ChatHandlerInfo(
    val handlerId: String,
    val name: String,
    val iconPath: String?,
    val active: Boolean,
)

/**
 * Extensions found inside the app itself. iOS ships them bundled (code cannot be downloaded
 * there), as `App.app/JamiExtensions/<id>` plus `App.app/Frameworks/<id>.framework`; every
 * other platform has none.
 */
fun interface BundledExtensions {
    /** Root folders of the extensions shipped with the app. */
    fun roots(): List<String>
}

object NoBundledExtensions : BundledExtensions {
    override fun roots(): List<String> = emptyList()
}

/**
 * The daemon's extension ("plugin") API for the UI, after the reference's `ExtensionUtils`
 * and settings fragments: the master switch, the list of extensions with their on/off state,
 * their preferences (global or per account), and the chat handlers per conversation.
 *
 * Bundled extensions need one thing the daemon cannot do: the app's folder moves with every
 * install and update, while the daemon remembers loaded extensions by path. [start] therefore
 * carries a remembered bundled extension over to its new path and forgets the old one.
 */
class ExtensionsService(
    private val bridge: DaemonBridgeApi,
    private val bundled: BundledExtensions = NoBundledExtensions,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Whether this platform has extensions at all; everything else is a no-op without them. */
    val isSupported: Boolean get() = bridge.supportsExtensions

    private val _enabled = MutableStateFlow(false)

    /** The master switch ("Extensions" in the app settings). */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _extensions = MutableStateFlow<List<ExtensionInfo>>(emptyList())
    val extensions: StateFlow<List<ExtensionInfo>> = _extensions.asStateFlow()

    /** After the daemon has started: moves bundled extensions to this run's paths, then reads the state. */
    suspend fun start() {
        if (!isSupported) return
        withContext(ioDispatcher) {
            val roots = bundled.roots()
            if (roots.isNotEmpty()) migrateBundledPaths(roots)
        }
        refresh()
    }

    private fun migrateBundledPaths(roots: List<String>) {
        val byFolder = roots.associateBy { it.substringAfterLast('/') }
        for (old in bridge.getLoadedPlugins()) {
            if (old in roots) continue
            val parent = old.substringBeforeLast('/', "")
            if (!parent.endsWith("/$BUNDLE_FOLDER")) continue // installed from a file: not ours to move
            val current = byFolder[old.substringAfterLast('/')]
            // unloadPlugin also drops the path from the daemon's list when it never loaded,
            // which is the case for a path from an earlier install.
            bridge.unloadPlugin(old)
            if (current != null) {
                val loaded = bridge.loadPlugin(current)
                Log.i(TAG, "Bundled extension moved to this install: ${current.substringAfterLast('/')}, loaded=$loaded")
            }
        }
    }

    /** Re-reads the switch and the list. */
    suspend fun refresh() {
        if (!isSupported) return
        val (on, list) = withContext(ioDispatcher) {
            val loaded = bridge.getLoadedPlugins().toSet()
            val bundledRoots = bundled.roots()
            val roots = (bridge.getInstalledPlugins() + bundledRoots).distinct()
            bridge.getPluginsEnabled() to roots.mapNotNull { root ->
                val details = bridge.getPluginDetails(root)
                if (details.isEmpty()) return@mapNotNull null
                ExtensionInfo(
                    rootPath = root,
                    id = details["id"] ?: root.substringAfterLast('/'),
                    name = details["name"]?.takeIf { it.isNotBlank() } ?: root.substringAfterLast('/'),
                    description = details["description"] ?: "",
                    version = details["version"] ?: "",
                    iconPath = details["iconPath"]?.let { pngIcon(it) },
                    loaded = root in loaded,
                    bundled = root in bundledRoots,
                )
            }.sortedBy { it.name.lowercase() }
        }
        _enabled.value = on
        _extensions.value = list
    }

    suspend fun setEnabled(on: Boolean) {
        if (!isSupported) return
        withContext(ioDispatcher) { bridge.setPluginsEnabled(on) }
        refresh()
    }

    /** Switches one extension on or off. Returns false when the daemon could not load it. */
    suspend fun setLoaded(rootPath: String, on: Boolean): Boolean {
        if (!isSupported) return false
        val ok = withContext(ioDispatcher) {
            if (on) bridge.loadPlugin(rootPath) else { bridge.unloadPlugin(rootPath); true }
        }
        refresh()
        return ok
    }

    /** The preferences of an extension; [accountId] empty for the global ones. */
    suspend fun preferences(rootPath: String, accountId: String): List<ExtensionPreference> {
        if (!isSupported) return emptyList()
        return withContext(ioDispatcher) {
            val values = bridge.getPluginPreferencesValues(rootPath, accountId)
            bridge.getPluginPreferences(rootPath, accountId).mapNotNull { p ->
                val key = p["key"] ?: return@mapNotNull null
                val default = p["defaultValue"] ?: ""
                ExtensionPreference(
                    key = key,
                    type = p["type"] ?: "",
                    title = p["title"] ?: key,
                    summary = p["summary"] ?: "",
                    defaultValue = default,
                    value = values[key] ?: default,
                    entries = splitList(p["entries"]),
                    entryValues = splitList(p["entryValues"]),
                )
            }
        }
    }

    suspend fun setPreference(rootPath: String, accountId: String, key: String, value: String): Boolean {
        if (!isSupported) return false
        return withContext(ioDispatcher) { bridge.setPluginPreference(rootPath, accountId, key, value) }
    }

    suspend fun resetPreferences(rootPath: String, accountId: String): Boolean {
        if (!isSupported) return false
        return withContext(ioDispatcher) { bridge.resetPluginPreferencesValues(rootPath, accountId) }
    }

    /**
     * The chat handlers of the loaded extensions and their state in one conversation, as the
     * reference's chat "Extensions" list. Empty while the master switch is off.
     */
    suspend fun chatHandlers(accountId: String, conversationId: String): List<ChatHandlerInfo> {
        if (!isSupported) return emptyList()
        return withContext(ioDispatcher) {
            if (!bridge.getPluginsEnabled()) return@withContext emptyList()
            val active = bridge.getChatHandlerStatus(accountId, conversationId).toSet()
            bridge.getChatHandlers().mapNotNull { id ->
                val details = bridge.getChatHandlerDetails(id)
                val name = details["name"] ?: return@mapNotNull null
                ChatHandlerInfo(id, name, details["iconPath"]?.let { pngIcon(it) }, id in active)
            }
        }
    }

    suspend fun setChatHandler(accountId: String, conversationId: String, handlerId: String, on: Boolean) {
        if (!isSupported) return
        withContext(ioDispatcher) { bridge.toggleChatHandler(handlerId, accountId, conversationId, on) }
    }

    private companion object {
        const val TAG = "ExtensionsService"

        /** The folder bundled extensions live in, inside the app (see the daemon patch). */
        const val BUNDLE_FOLDER = "JamiExtensions"

        /** The daemon reports the manifest's icon, often an SVG; a PNG beside it is what we can draw. */
        fun pngIcon(path: String): String = if (path.endsWith(".svg")) path.removeSuffix(".svg") + ".png" else path

        /** Lists in preference maps come as "[a, b, c]" or "a,b,c". */
        fun splitList(raw: String?): List<String> =
            raw?.trim()?.removePrefix("[")?.removeSuffix("]")?.split(',')
                ?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
    }
}
