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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.jami.model.DataTransfer
import net.jami.model.Uri
import net.jami.services.AccountService
import net.jami.services.DeviceRuntimeService
import net.jami.utils.Log

/** What a file may be filtered down to. [All] is not a kind, it is the absence of a filter. */
enum class FileKind { All, Images, Videos, Audio, Other }

/** One transfer as the files grid shows it. */
data class ConversationFileItem(
    /** The commit id. Unique within a conversation, so it keys the grid. */
    val id: String,
    val fileId: String?,
    val displayName: String,
    /** Milliseconds, as everything else in the UI layer. */
    val timestamp: Long,
    /** Bytes, 0 when the daemon did not say. */
    val totalSize: Long,
    val kind: FileKind,
    /**
     * Where the file is on this device, or null when it was never downloaded. A thumbnail can
     * only be drawn for a path that exists, which is why this is resolved here and not guessed
     * from [kind].
     */
    val localPath: String?,
) {
    /** A picture or video with bytes on disk: the grid can draw the file itself. */
    val hasPreview: Boolean get() = localPath != null && (kind == FileKind.Images || kind == FileKind.Videos)
}

data class ConversationFilesState(
    val accountId: String = "",
    val conversationId: String = "",
    /** Every transfer found, newest first, before the chip filter. */
    val files: List<ConversationFileItem> = emptyList(),
    val filter: FileKind = FileKind.All,
    val isLoading: Boolean = true,
) {
    /** What the grid shows: [files] narrowed by [filter]. */
    val visibleFiles: List<ConversationFileItem>
        get() = if (filter == FileKind.All) files else files.filter { it.kind == filter }

    /** A chip is offered only when it would select something. */
    val availableKinds: Set<FileKind>
        get() = files.mapTo(mutableSetOf()) { it.kind }
}

/**
 * Every file shared in a conversation — the reference's `ConversationGalleryFragment`, minus its
 * views, plus the kind filter.
 *
 * **Why this asks the daemon instead of reading the loaded messages.** The obvious shortcut is to
 * filter `ChatViewModel`'s message list, which is what `MediaGalleryScreen` used to do. That list
 * only holds the history the chat has paged in, so the gallery silently showed a subset: correct
 * on a short conversation, short by an unknowable amount on a long one, and never visibly wrong.
 * `searchConversation` asks the daemon for the whole swarm, which is what both screens need and
 * what the reference does.
 *
 * Results stream in batches and the daemon does not promise an order, so they are accumulated and
 * sorted here; the flow ends when the daemon reports the search complete.
 */
class ConversationFilesViewModel(
    private val accountService: AccountService,
    private val deviceRuntimeService: DeviceRuntimeService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ViewModel() {

    private val _state = MutableStateFlow(ConversationFilesState())
    val state: StateFlow<ConversationFilesState> = _state.asStateFlow()

    private var searchJob: Job? = null

    /** Load [conversationId]'s files for the current account. Re-loading the same one is a no-op. */
    fun load(conversationId: String) {
        val accountId = accountService.currentAccount.value?.accountId ?: return
        if (_state.value.conversationId == conversationId &&
            _state.value.accountId == accountId &&
            searchJob != null
        ) return
        searchJob?.cancel()
        // The filter is deliberately not carried across conversations: it belongs to what is
        // being looked at, not to the screen.
        _state.value = ConversationFilesState(accountId = accountId, conversationId = conversationId)

        searchJob = scope.launch {
            val uri = Uri(Uri.SWARM_SCHEME, conversationId)
            try {
                accountService.searchConversation(
                    accountId = accountId,
                    conversationUri = uri,
                    query = "",
                    type = DATA_TRANSFER_TYPE,
                ).collect { result ->
                    val batch = result.messages.mapNotNull { toItem(accountId, conversationId, it) }
                    if (batch.isEmpty()) return@collect
                    _state.update { s ->
                        // The daemon can repeat a commit across batches; keyed by id so it
                        // cannot appear twice in the grid.
                        val merged = (s.files + batch).associateBy { it.id }.values
                        s.copy(files = merged.sortedByDescending { it.timestamp }, isLoading = false)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "searchConversation for files failed", e)
            }
            // The flow completes when the daemon says the search is done — including when it
            // found nothing at all, which is the empty state rather than a permanent spinner.
            _state.update { it.copy(isLoading = false) }
        }
    }

    fun setFilter(kind: FileKind) {
        _state.update { it.copy(filter = kind) }
    }

    /**
     * A flat search result, as the daemon returns it.
     *
     * Search results carry the message fields at the top level, not under a `body` map the way a
     * loaded swarm message does, and they never carry transfer progress — so completeness is
     * decided by asking whether the file is actually on disk, not by the status the daemon would
     * have attached. The reference skips that step and consequently renders every searched
     * transfer as a generic file cell, thumbnails included; resolving the path here is what lets
     * the grid show the picture.
     */
    private fun toItem(accountId: String, conversationId: String, message: Map<String, String>): ConversationFileItem? {
        val id = message["id"] ?: return null
        val displayName = message["displayName"]?.ifEmpty { null }
            ?: message["name"]?.ifEmpty { null }
            ?: message["fileId"]?.ifEmpty { null }
            ?: return null
        val fileId = message["fileId"]?.ifEmpty { null }
            ?: message["tid"]?.ifEmpty { null }?.let { "${id}_$it" }
        val sizeFromMessage = message["totalSize"]?.toLongOrNull() ?: 0L

        // DataTransfer owns the extension-to-kind tables; building one keeps that knowledge in a
        // single place rather than duplicating three extension sets in this file.
        val transfer = DataTransfer(
            fileId = fileId,
            accountId = accountId,
            peerUri = message["author"] ?: "",
            displayName = displayName,
            isOutgoing = false,
            timestamp = 0L,
            totalSize = sizeFromMessage,
            bytesProgress = 0L,
        )
        val kind = when {
            transfer.isPicture -> FileKind.Images
            transfer.isVideo -> FileKind.Videos
            transfer.isAudio -> FileKind.Audio
            else -> FileKind.Other
        }

        val info = fileId?.let {
            try {
                accountService.fileTransferInfo(accountId, conversationId, it)
            } catch (e: Exception) {
                Log.w(TAG, "fileTransferInfo failed for $it: ${e.message}")
                null
            }
        }
        val totalSize = if (info != null && info.totalSize > 0L) info.totalSize else sizeFromMessage
        val path = info?.path?.takeIf { p ->
            p.isNotEmpty() && deviceRuntimeService.fileExists(p) &&
                totalSize > 0L && (info.bytesProgress) >= totalSize
        }

        return ConversationFileItem(
            id = id,
            fileId = fileId,
            displayName = displayName,
            timestamp = (message["timestamp"]?.toLongOrNull() ?: 0L) * 1000L,
            totalSize = totalSize,
            kind = kind,
            localPath = path,
        )
    }

    public override fun onCleared() {
        searchJob?.cancel()
        super.onCleared()
    }

    companion object {
        private const val TAG = "ConversationFilesViewModel"
        const val DATA_TRANSFER_TYPE = "application/data-transfer+json"
    }
}
