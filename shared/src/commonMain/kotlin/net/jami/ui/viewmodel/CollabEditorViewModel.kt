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
package net.jami.ui.viewmodel

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.jami.model.Uri
import net.jami.services.AccountService
import net.jami.services.CollaborationService
import net.jami.services.DeviceRuntimeService
import net.jami.utils.FileUtils
import net.jami.ui.platform.CollabEditorHost
import net.jami.ui.platform.CollabEditorPage
import net.jami.ui.platform.jsString
import net.jami.utils.Log
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** What the text under the caret is set in — fed by the page's `onSelection`. */
data class EditorFormats(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    /** "bullet", "ordered", or empty. */
    val list: String = "",
    val link: String = "",
    /** 0 = normal text, 1..3 = heading level. */
    val header: Int = 0,
    /** A font id, empty for the editor's own. */
    val font: String = "",
    /** Points; 0 = no size of its own. */
    val size: Double = 0.0,
    /** "", "center", "right", "justify". */
    val align: String = "",
    /** The size, in points, of text that has none of its own; 0 until the page says. */
    val defaultSize: Int = 0,
)

/** A font a document may name: its id there and its family label. */
data class DocumentFont(val id: String, val family: String)

data class CollabEditorState(
    val documentName: String = "",
    val isLoading: Boolean = true,
    val openFailed: Boolean = false,
    /** Other *people* editing — one person on two devices is two carets but one person. */
    val othersEditing: Int = 0,
    /** Only the author may rename (the daemon refuses anyone else). */
    val canRename: Boolean = false,
    val formats: EditorFormats = EditorFormats(),
    val fonts: List<DocumentFont> = emptyList(),
    /** Non-null once the document was removed: true for everyone, false for this device. */
    val removedEverywhere: Boolean? = null,
    /** The checkpoints to choose from while the history is open; null when it is not. */
    val history: List<VersionRow>? = null,
    /** The version being read instead of the document, or null. */
    val shownVersion: VersionRow? = null,
    /** Pictures an export could not include, waiting for the user to say whether to go on. */
    val missingImages: Int = 0,
    /** The picture the selection is on, which the toolbar acts on; null when it is on text. */
    val selectedImage: SelectedImage? = null,
)

/** The picture under the caret: its attachment id, and the width it is drawn at (0 = its own). */
data class SelectedImage(val id: String, val width: Int)

/**
 * A checkpoint as the history lists it. [authorName] is null when the author is not known at
 * all; [isMe] lets the screen say "You" in the user's language.
 */
data class VersionRow(
    val commitId: String,
    val authorName: String?,
    val isMe: Boolean,
    /** Milliseconds. */
    val timestamp: Long,
    val deltas: Int,
)

/** What the page can write a document out as, besides PDF, which is printed. */
enum class ExportFormat(val pageName: String, val extension: String) {
    HTML("html", "html"),
    MARKDOWN("md", "md"),
    TEXT("txt", "txt"),
}

sealed class CollabEditorMessage {
    data object SendFailed : CollabEditorMessage()
    data object NoHistory : CollabEditorMessage()
    data object VersionRestored : CollabEditorMessage()
    data object VersionUnchanged : CollabEditorMessage()
    data object RestoreFailed : CollabEditorMessage()
    data object ImageTooLarge : CollabEditorMessage()
    data object ImageFailed : CollabEditorMessage()
    data object ExportFailed : CollabEditorMessage()
    /** An exported copy written to [path], for the screen to hand to the share sheet. */
    data class ShareFile(val path: String) : CollabEditorMessage()
}

/**
 * The collaborative editor — the reference's `CollabEditorActivity` without its views.
 *
 * The page (Quill + Yjs) owns the replica; this relays bytes between it and the daemon, keeps
 * the toolbar in step with the caret, and owns the open/close pairing the daemon requires.
 *
 * Everything runs on [scope]'s dispatcher — the main thread in the app — so the page's calls,
 * which arrive on WebView threads, are serialized in order without locks, and calls into the
 * page happen where WebViews demand.
 */
@OptIn(ExperimentalEncodingApi::class)
class CollabEditorViewModel(
    private val collaborationService: CollaborationService,
    private val accountService: AccountService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    /** Where the closing call runs once [scope] is cancelled. */
    private val closeDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
    /** Where exported copies are written; without it there is no export but PDF. */
    private val deviceRuntimeService: DeviceRuntimeService? = null,
) : ViewModel(), CollabEditorHost {

    private val _state = MutableStateFlow(CollabEditorState())
    val state: StateFlow<CollabEditorState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<CollabEditorMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<CollabEditorMessage> = _messages.asSharedFlow()

    private var accountId = ""
    private var conversation = Uri.fromId("")
    private var documentId = ""
    private var started = false

    private var page: CollabEditorPage? = null
    private var pageReady = false
    private var opened = false

    /** Local updates the page made before the document was read; sent once it was. */
    private val pendingLocalUpdates = mutableListOf<String>()

    /** Peers currently in the document, as "peerId/clientId". */
    private val present = HashSet<String>()
    private val peers = HashMap<String, Pair<String, String>>()

    /** The caret, throttled: a caret that stopped moving is still reported, as its last place. */
    private val awarenessOut = MutableStateFlow<String?>(null)

    /** Start editing [documentId]. Idempotent: a recomposition does not reopen. */
    fun start(accountId: String, conversationId: String, documentId: String, name: String) {
        if (started) return
        started = true
        this.accountId = accountId
        this.conversation = Uri(Uri.SWARM_SCHEME, conversationId)
        this.documentId = documentId
        _state.update { it.copy(documentName = name) }
        scope.launch {
            // Send at once, then at most every interval: a StateFlow collector only ever sees the
            // newest caret, so the last place is always sent, and a still caret costs nothing.
            awarenessOut.filterNotNull().collect { state ->
                try {
                    collaborationService.setAwareness(accountId, conversation, documentId, state)
                } catch (e: Exception) {
                    Log.w(TAG, "awareness: ${e.message}")
                }
                delay(AWARENESS_INTERVAL_MS)
            }
        }
        maybeOpen()
    }

    /** The view attaches the page when it can be called, and detaches it when it goes away. */
    fun attachPage(page: CollabEditorPage?) {
        this.page = page
        if (page == null) pageReady = false
    }

    // ==================== The page's calls (CollabEditorHost) ====================

    override fun onReady() {
        scope.launch {
            pageReady = true
            loadFonts()
            maybeOpen()
        }
    }

    override fun onUpdate(base64: String) {
        scope.launch {
            // The page starts empty and immediately reports the state it is in. Sending that
            // before the document has been read would tell the others this replica emptied it.
            if (!opened) pendingLocalUpdates += base64 else sendUpdate(base64)
        }
    }

    override fun onAwareness(state: String) {
        scope.launch { if (opened) awarenessOut.value = state }
    }

    override fun onSelection(json: String) {
        scope.launch { showFormats(json) }
    }

    override fun onLog(message: String) {
        Log.w(TAG, message)
    }

    override fun attachment(attachmentId: String): ByteArray? {
        if (attachmentId.isEmpty() || documentId.isEmpty()) return null
        return try {
            collaborationService.attachmentBlocking(accountId, conversation, documentId, attachmentId)
                .takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "attachment $attachmentId: ${e.message}")
            null
        }
    }

    override fun openExternal(url: String) {
        _externalLinks.tryEmit(url)
    }

    private val _externalLinks = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Links followed in the document, for the screen to hand to the platform. */
    val externalLinks: SharedFlow<String> = _externalLinks.asSharedFlow()

    // ==================== Opening ====================

    private fun maybeOpen() {
        if (!started || !pageReady || opened || _state.value.openFailed) return
        scope.launch { open() }
    }

    private suspend fun open() {
        val state = try {
            collaborationService.openDocument(accountId, conversation, documentId)
        } catch (e: Exception) {
            Log.e(TAG, "open $documentId", e)
            ByteArray(0)
        }
        // The whole document as one update; an empty answer is how the daemon says no.
        // Showing an empty page instead would look like a document that simply never syncs.
        if (state.isEmpty()) {
            Log.e(TAG, "open $documentId: the daemon returned no state")
            _state.update { it.copy(isLoading = false, openFailed = true) }
            return
        }
        opened = true
        Log.d(TAG, "open $documentId: ${state.size} bytes of state")
        call("applyUpdate", jsString(encode(state)))
        _state.update { it.copy(isLoading = false) }
        pendingLocalUpdates.forEach { sendUpdate(it) }
        pendingLocalUpdates.clear()
        listen()
        refreshRenameAuthorization()
        if (_state.value.documentName.isEmpty()) refreshName()
        showParticipants()
    }

    private fun listen() {
        scope.launch {
            collaborationService.updatesFor(accountId, conversation, documentId).collect { update ->
                call("applyUpdate", jsString(encode(update)))
            }
        }
        scope.launch {
            collaborationService.awarenessFor(accountId, conversation, documentId).collect { a ->
                val (name, color) = peerFor(a.peerId)
                present += a.peerId + "/" + a.clientId
                call("applyAwareness", jsString(a.peerId), a.clientId.toString(), jsString(a.state), jsString(name), jsString(color))
                showParticipants()
            }
        }
        scope.launch {
            collaborationService.departuresFor(accountId, conversation, documentId).collect { left ->
                present -= left.peerId + "/" + left.clientId
                call("removeCursor", jsString(left.peerId), left.clientId.toString())
                showParticipants()
            }
        }
        scope.launch {
            collaborationService.renamesFor(accountId, conversation, documentId).collect { name ->
                _state.update { it.copy(documentName = name) }
            }
        }
        scope.launch {
            collaborationService.removalsFor(accountId, conversation, documentId).collect { everywhere ->
                // Either removal may be announced more than once, and a removal here may be
                // followed by one everywhere: the first one is what the user is told about.
                if (_state.value.removedEverywhere == null) _state.update { it.copy(removedEverywhere = everywhere) }
            }
        }
        scope.launch {
            // A peer's update can name an image before its bytes arrive: once they do, the page
            // asks for the image again.
            collaborationService.attachmentsFor(accountId, conversation, documentId).collect { id ->
                call("attachmentAdded", jsString(id))
            }
        }
    }

    private suspend fun sendUpdate(base64: String) {
        try {
            collaborationService.applyUpdate(accountId, conversation, documentId, decode(base64))
        } catch (e: Exception) {
            Log.e(TAG, "apply", e)
            _messages.emit(CollabEditorMessage.SendFailed)
        }
    }

    private suspend fun refreshName() {
        try {
            val name = collaborationService.name(accountId, conversation, documentId)
            if (name.isNotEmpty()) _state.update { it.copy(documentName = name) }
        } catch (e: Exception) {
            Log.w(TAG, "name: ${e.message}")
        }
    }

    private suspend fun refreshRenameAuthorization() {
        val self = selfId() ?: return
        try {
            val documents = collaborationService.documents(accountId, conversation)
            val canRename = documents.any { it.id == documentId && it.author?.let { a -> Uri.fromString(a).rawRingId } == self }
            _state.update { it.copy(canRename = canRename) }
        } catch (e: Exception) {
            Log.w(TAG, "documents: ${e.message}")
        }
    }

    internal fun selfId(): String? =
        accountService.getAccount(accountId)?.username?.takeIf { it.isNotEmpty() }?.let { Uri.fromString(it).rawRingId }

    // ==================== Toolbar ====================

    fun toggle(format: String) = call("toggle", jsString(format))
    fun setHeader(level: Int) = call("setHeader", level.toString())
    fun setFont(id: String) = call("setFont", jsString(id))
    /** 0 for the default size. */
    fun setSize(points: Int) = call("setSize", points.toString())
    fun setList(style: String) = call("setList", jsString(style))
    /** "" (left) is sent as "left", as the reference does. */
    fun setAlign(style: String) = call("setAlign", jsString(style.ifEmpty { "left" }))
    /** Empty removes the link. */
    fun setLink(href: String) = call("setLink", jsString(href.trim()))
    fun clearFormat() = call("clearFormat")
    fun undo() = call("undo")
    fun redo() = call("redo")

    fun rename(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            try {
                collaborationService.setName(accountId, conversation, documentId, trimmed)
                _state.update { it.copy(documentName = trimmed) }
            } catch (e: Exception) {
                Log.e(TAG, "rename", e)
            }
        }
    }

    private fun showFormats(json: String) {
        val selection = try {
            Json.parseToJsonElement(json).jsonObject
        } catch (e: Exception) {
            return
        }
        val formats = selection["formats"] as? JsonObject ?: return
        val image = (selection["image"] as? JsonObject)?.let { picture ->
            val id = (picture["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            if (id.isEmpty()) null
            else SelectedImage(id, (picture["width"] as? JsonPrimitive)?.intOrNull ?: 0)
        }
        fun str(key: String) = (formats[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        fun bool(key: String) = (formats[key] as? JsonPrimitive)?.booleanOrNull == true
        _state.update { s ->
            s.copy(
                formats = EditorFormats(
                    bold = bool("bold"),
                    italic = bool("italic"),
                    underline = bool("underline"),
                    strike = bool("strike"),
                    list = str("list"),
                    link = str("link"),
                    header = (formats["header"] as? JsonPrimitive)?.intOrNull ?: 0,
                    font = str("font"),
                    size = (formats["size"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                    align = str("align"),
                    defaultSize = (selection["defaultSize"] as? JsonPrimitive)?.intOrNull ?: s.formats.defaultSize,
                ),
                selectedImage = image,
            )
        }
    }

    /** Ask the page which fonts a document may name. */
    private fun loadFonts() {
        val page = page ?: return
        page.ask("fonts") { answer ->
            // The function returns the list as JSON text, which the bridge hands back encoded
            // as a JSON string in turn.
            val fonts = try {
                val text = Json.parseToJsonElement(answer ?: "null").jsonPrimitive.content
                (Json.parseToJsonElement(text) as JsonArray).map {
                    val o = it.jsonObject
                    DocumentFont(o["id"]!!.jsonPrimitive.content, o["family"]!!.jsonPrimitive.content)
                }
            } catch (e: Exception) {
                emptyList()
            }
            _state.update { it.copy(fonts = fonts) }
        }
    }

    // ==================== History ====================

    /** Open the list of checkpoints; says so instead when there is none. */
    fun showHistory() {
        scope.launch {
            val versions = try {
                collaborationService.history(accountId, conversation, documentId, HISTORY_LIMIT)
            } catch (e: Exception) {
                Log.e(TAG, "history", e)
                return@launch
            }
            if (versions.isEmpty()) {
                _messages.emit(CollabEditorMessage.NoHistory)
                return@launch
            }
            // A checkpoint is written by whoever made the changes it holds: without a name
            // against each entry the history of a shared document reads as one person's.
            val self = selfId()
            val rows = versions.map { v ->
                val author = v.author.takeIf { it.isNotEmpty() }
                val id = author?.let { Uri.fromString(it).rawRingId }
                val isMe = id != null && id == self
                val name = when {
                    author == null || isMe -> null
                    else -> nameOf(author)
                }
                VersionRow(v.commitId, name, isMe, v.timestamp * 1000, v.deltas)
            }
            _state.update { it.copy(history = rows) }
        }
    }

    fun dismissHistory() = _state.update { it.copy(history = null) }

    /** Read [version] in place of the document, which keeps taking everyone's changes. */
    fun showVersion(version: VersionRow) {
        _state.update { it.copy(history = null) }
        scope.launch {
            val past = try {
                collaborationService.stateAt(accountId, conversation, documentId, version.commitId)
            } catch (e: Exception) {
                Log.e(TAG, "version", e)
                return@launch
            }
            if (past.isEmpty()) {
                Log.e(TAG, "version ${version.commitId}: no state")
                return@launch
            }
            call("showVersion", jsString(encode(past)))
            _state.update { it.copy(shownVersion = version) }
        }
    }

    fun leaveVersion() {
        call("leaveVersion")
        _state.update { it.copy(shownVersion = null) }
    }

    /**
     * Make the document say again what the version being read says — an ordinary edit that
     * travels the usual way, never a rewind only this replica agreed to. The version bar stays
     * until the page says it left the version: removing it on a failure would leave a
     * read-only document with no way back.
     */
    fun restoreVersion() {
        val page = page ?: return
        page.ask("restoreVersion") { answer ->
            scope.launch {
                when (answer) {
                    "true" -> {
                        _state.update { it.copy(shownVersion = null) }
                        _messages.emit(CollabEditorMessage.VersionRestored)
                    }
                    "false" -> {
                        _state.update { it.copy(shownVersion = null) }
                        _messages.emit(CollabEditorMessage.VersionUnchanged)
                    }
                    else -> _messages.emit(CollabEditorMessage.RestoreFailed)
                }
            }
        }
    }

    // ==================== Images ====================

    /**
     * Add a picture to the document at the caret. [width] and [height] lay it out before its
     * bytes are drawn; 0 when unknown.
     */
    fun attachImage(bytes: ByteArray, width: Int, height: Int) {
        scope.launch {
            if (bytes.size > MAX_ATTACHMENT_BYTES) {
                _messages.emit(CollabEditorMessage.ImageTooLarge)
                return@launch
            }
            val id = try {
                collaborationService.addAttachment(accountId, conversation, documentId, bytes)
            } catch (e: Exception) {
                Log.e(TAG, "attachment", e)
                ""
            }
            if (id.isEmpty()) {
                _messages.emit(CollabEditorMessage.ImageFailed)
                return@launch
            }
            call("insertImage", jsString(id), width.coerceAtLeast(0).toString(), height.coerceAtLeast(0).toString())
        }
    }

    /**
     * Takes the selected picture out of the document. The bytes stay an attachment of the
     * conversation: a peer may still be drawing it, and a past version still holds it.
     */
    fun deleteImage() = call("deleteImage")

    fun imageUnreadable() {
        _messages.tryEmit(CollabEditorMessage.ImageFailed)
    }

    // ==================== Export ====================

    private var pendingExport: Pair<ExportFormat, List<String>>? = null

    /** PDF is not written by the page: the platform prints the page itself, pictures and all. */
    fun exportToPdf() {
        val name = _state.value.documentName
        val printed = page?.print(name.ifEmpty { "Document" }) ?: false
        if (!printed) _messages.tryEmit(CollabEditorMessage.ExportFailed)
    }

    /**
     * Write the document out as [format], with the bytes of every picture put in where the page
     * named one, and hand the file over.
     *
     * @param without pictures already known to be missing, left out by the page.
     */
    fun export(format: ExportFormat, without: List<String> = emptyList()) {
        val page = page ?: return
        val dropped = JsonArray(without.map { JsonPrimitive(it) }).toString()
        page.ask("exportAs", jsString(format.pageName), jsString(_state.value.documentName), dropped) { answer ->
            scope.launch { written(format, without, answer) }
        }
    }

    /** The user chose to export without the pictures this device does not hold. */
    fun exportAnyway() {
        val (format, without) = pendingExport ?: return
        pendingExport = null
        _state.update { it.copy(missingImages = 0) }
        export(format, without)
    }

    fun cancelExport() {
        pendingExport = null
        _state.update { it.copy(missingImages = 0) }
    }

    private suspend fun written(format: ExportFormat, without: List<String>, answer: String?) {
        val written = try {
            if (answer.isNullOrEmpty() || answer == "null") null else Json.parseToJsonElement(answer).jsonObject
        } catch (e: Exception) {
            Log.e(TAG, "export", e)
            null
        }
        val scheme = (written?.get("scheme") as? JsonPrimitive)?.content.orEmpty()
        if (written == null || scheme.isEmpty()) {
            _messages.emit(CollabEditorMessage.ExportFailed)
            return
        }
        val text = (written["text"] as? JsonPrimitive)?.content.orEmpty()
        val named = (written["attachments"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
        if (named.isEmpty()) {
            share(text, format)
            return
        }
        // One this device does not hold answers with nothing rather than failing; a failure
        // is the export breaking, and is reported as that.
        val bytes = try {
            named.associateWith { collaborationService.attachment(accountId, conversation, documentId, it) }
        } catch (e: Exception) {
            Log.e(TAG, "export", e)
            _messages.emit(CollabEditorMessage.ExportFailed)
            return
        }
        val absent = named.filter { bytes[it]?.isEmpty() != false }
        if (absent.isEmpty()) {
            share(embedPictures(bytes, text, scheme), format)
        } else {
            // Together with the ones already left out: a picture dropped once stays dropped.
            pendingExport = format to (without + absent)
            _state.update { it.copy(missingImages = absent.size) }
        }
    }

    private suspend fun share(text: String, format: ExportFormat) {
        val path = exportFile(text, format.extension)
        if (path == null) _messages.emit(CollabEditorMessage.ExportFailed)
        else _messages.emit(CollabEditorMessage.ShareFile(path))
    }

    /**
     * The copy as a file named after the document, in a directory of its own: two exports of one
     * document share a file name, and the second must not overwrite a copy still being read.
     */
    private fun exportFile(text: String, extension: String): String? {
        val root = deviceRuntimeService?.getCachePath() ?: return null
        return try {
            val directory = FileUtils.joinPath(root, "collab-export", randomDirectoryName())
            FileUtils.mkdirs(directory)
            val path = FileUtils.joinPath(directory, exportFileName(_state.value.documentName, extension))
            if (FileUtils.writeText(path, text)) path else null
        } catch (e: Exception) {
            Log.e(TAG, "export", e)
            null
        }
    }

    // ==================== Participants ====================

    private fun showParticipants() {
        val others = present.mapTo(HashSet()) { it.substringBefore('/') }.size
        _state.update { it.copy(othersEditing = others) }
    }

    /**
     * The name and colour to write on a peer's caret. A name not known yet shows a fragment of
     * the id; carets move constantly, so the next awareness event carries the corrected label.
     */
    private fun peerFor(peerId: String): Pair<String, String> {
        val color = peers[peerId]?.second ?: CURSOR_COLORS[peers.size % CURSOR_COLORS.size]
        val name = nameOf(peerId)
        return (name to color).also { peers[peerId] = it }
    }

    /** A peer's profile name or registered name; a fragment of the id when neither is known. */
    private fun nameOf(peer: String): String {
        val contact = accountService.getAccount(accountId)?.getContactFromCache(Uri.fromString(peer))
        return contact?.displayName?.takeIf { it.isNotBlank() }
            ?: contact?.username?.takeIf { it.isNotBlank() }
            ?: shortId(Uri.fromString(peer).rawRingId)
    }

    // ==================== Plumbing ====================

    private fun call(function: String, vararg args: String) {
        page?.call(function, *args)
    }

    private fun encode(data: ByteArray): String = Base64.Default.encode(data)
    private fun decode(data: String): ByteArray = Base64.Default.decode(data)

    public override fun onCleared() {
        val wasOpened = opened
        opened = false
        page = null
        scope.cancel()
        if (wasOpened) {
            // Fire and forget, outside the cancelled scope: the daemon must learn this replica
            // is gone so the others stop showing its caret, and an editing session left open
            // in the daemon is a leak.
            CoroutineScope(closeDispatcher + NonCancellable).launch {
                try {
                    collaborationService.closeDocument(accountId, conversation, documentId)
                } catch (e: Exception) {
                    Log.w(TAG, "close: ${e.message}")
                }
            }
        }
        super.onCleared()
    }

    internal companion object {
        const val TAG = "CollabEditorVM"
        const val AWARENESS_INTERVAL_MS = 200L
        val CURSOR_COLORS = listOf("#E53935", "#1E88E5", "#43A047", "#FB8C00", "#8E24AA", "#00ACC1", "#F4511E")
        fun shortId(id: String) = if (id.length > 8) id.substring(0, 8) else id

        const val HISTORY_LIMIT = 50

        /** The daemon's own ceiling for one attachment. */
        const val MAX_ATTACHMENT_BYTES = 16 * 1024 * 1024

        private fun randomDirectoryName(): String =
            (1..16).joinToString("") { kotlin.random.Random.nextInt(16).toString(16) }

        /** The document's name made into something a file system takes. */
        fun exportFileName(documentName: String, extension: String): String {
            var name = documentName
                .map { if (it.isISOControl() || it in "/\\:*?\"<>|") ' ' else it }
                .joinToString("")
                .trim()
            if (name.isEmpty()) name = "Document"
            return "${name.take(80).trim()}.$extension"
        }

        /** A picture's name as the page wrote it: `encodeURIComponent` of its attachment id. */
        fun uriComponent(id: String): String {
            val unreserved = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"
            val hex = "0123456789ABCDEF"
            val out = StringBuilder()
            for (byte in id.encodeToByteArray()) {
                val c = (byte.toInt() and 0xFF).toChar()
                if (byte >= 0 && unreserved.indexOf(c) >= 0) out.append(c)
                else out.append('%').append(hex[(byte.toInt() shr 4) and 0xF]).append(hex[byte.toInt() and 0xF])
            }
            return out.toString()
        }

        /**
         * The bytes of each picture, as a data URI, in place of the name the page wrote it under.
         * [scheme] is drawn afresh by the page for every export, so a peer writing out what looks
         * like a picture's name cannot have these bytes put in its place. In one pass: replacing
         * one picture at a time would copy the whole document once per picture.
         */
        @OptIn(ExperimentalEncodingApi::class)
        fun embedPictures(bytes: Map<String, ByteArray>, text: String, scheme: String): String {
            val pictures = HashMap<String, String>(bytes.size)
            val names = ArrayList<String>(bytes.size)
            for ((id, data) in bytes) {
                val name = uriComponent(id)
                names += name
                if (data.isNotEmpty()) {
                    pictures[name] = "data:${net.jami.ui.platform.guessImageMimeType(data)};base64,${Base64.Default.encode(data)}"
                }
            }
            val parts = text.split(scheme)
            if (parts.size == 1 || names.isEmpty()) return text
            // An id is written with encodeURIComponent, which leaves brackets alone, and one id
            // can open another: match the longest name first.
            names.sortByDescending { it.length }
            val out = StringBuilder(text.length)
            out.append(parts[0])
            for (part in parts.drop(1)) {
                val name = names.firstOrNull { part.startsWith(it) }
                val picture = name?.let { pictures[it] }
                if (picture == null) {
                    out.append(scheme).append(part)
                    continue
                }
                out.append(picture).append(part, name.length, part.length)
            }
            return out.toString()
        }
    }
}
