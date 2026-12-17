/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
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
package net.jami.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The editor page's files, read from `composeResources/files/collab/` and served from memory:
 * the page loads nothing but itself (`script-src 'self'`), so it needs an origin of its own,
 * and serving the bytes directly avoids extracting them anywhere.
 *
 * Only these names are ever served — a document is written by someone else, and a request
 * coming out of one must not be able to name any other file of the application.
 */
class CollabEditorAssets(val files: Map<String, ByteArray>) {
    fun mimeTypeOf(name: String): String? = MIME_TYPES[name]

    companion object {
        val MIME_TYPES = mapOf(
            "editor.html" to "text/html",
            "editor.js" to "text/javascript",
            "editor.css" to "text/css",
        )

        /** The iOS scheme; Android serves `https://appassets.androidplatform.net` instead. */
        const val APPLE_SCHEME = "jami-collab"
        const val APPLE_ORIGIN = "$APPLE_SCHEME://app"
        const val ANDROID_HOST = "appassets.androidplatform.net"
        const val ASSET_PATH = "/assets/collab/"
        const val ATTACHMENT_PATH = "/attachment/"

        /** Schemes a link in a document may open outside the editor; anything else is ignored. */
        val OPENABLE_SCHEMES = setOf("http", "https", "mailto")
    }
}

/** The page's calls into the application — the reference's `JamiBridge` interface, verbatim. */
interface CollabEditorHost {
    /** Last thing the page does after starting itself. */
    fun onReady()
    /** A local Y-CRDT update, base64. */
    fun onUpdate(base64: String)
    /** This window's caret, `{"p":..,"a":..}`, or empty to withdraw it. */
    fun onAwareness(state: String)
    /** The formats under the caret, as JSON. */
    fun onSelection(json: String)
    fun onLog(message: String)

    /**
     * An attachment's bytes for the page, or null while they have not arrived. May block: the
     * page is asking for a resource it is about to lay out and has nowhere to put a late answer.
     * Never called on the main thread on Android; on iOS it is, so keep it a memory/daemon read.
     */
    fun attachment(attachmentId: String): ByteArray?

    /** A link in the document was followed; open it outside the editor. */
    fun openExternal(url: String)
}

/** The application's calls into the page: `window.JamiEditor.<function>(<args>)`. */
interface CollabEditorPage {
    /** [args] are JavaScript literals, already quoted — see [jsString]. */
    fun call(function: String, vararg args: String)

    /**
     * Call and receive the returned value as JSON text ("null" when there was none), or null
     * when the call itself failed. [then] runs on the main thread.
     */
    fun ask(function: String, vararg args: String, then: (String?) -> Unit)

    /** Hand the rendered page to the platform's print system (PDF export). False if unsupported. */
    fun print(jobName: String): Boolean = false
}

/** An attachment's media type, from its first bytes — the reference's `guessMimeType`. */
fun guessImageMimeType(data: ByteArray): String = when {
    data.size > 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() -> "image/jpeg"
    data.size > 8 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() -> "image/png"
    data.size > 12 && data[0] == 'R'.code.toByte() && data[8] == 'W'.code.toByte() -> "image/webp"
    data.size > 6 && data[0] == 'G'.code.toByte() && data[1] == 'I'.code.toByte() -> "image/gif"
    else -> "application/octet-stream"
}

/** A JavaScript string literal for [value]. */
fun jsString(value: String): String = kotlinx.serialization.json.JsonPrimitive(value).toString()

/**
 * Hosts the bundled editor page: a WebView on Android, a WKWebView on iOS and macOS, nothing elsewhere.
 *
 * [onPage] receives the page once it can be called, and null when the view goes away.
 *
 * [obscured]: Compose is drawing something over the editor (a menu, a dialog, the loading
 * cover). Only macOS needs it: there the page is a native view laid over the Compose canvas,
 * above everything Compose draws, so it steps aside while it would hide what is on top.
 */
@Composable
expect fun CollabEditorView(
    assets: CollabEditorAssets,
    host: CollabEditorHost,
    onPage: (CollabEditorPage?) -> Unit,
    modifier: Modifier = Modifier,
    obscured: Boolean = false,
)
