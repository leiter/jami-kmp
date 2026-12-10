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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.jami.model.CollaborativeDocument
import net.jami.model.Conversation
import net.jami.model.Uri
import net.jami.services.AccountService
import net.jami.services.CollaborationService
import net.jami.services.ConversationFacade
import net.jami.utils.Log

/** One document as the list shows it. */
data class CollabDocumentRow(
    val id: String,
    /** Empty for an untitled document; the screen supplies the placeholder. */
    val name: String,
    /** Who created it, as a name to show; null when the daemon did not say. */
    val authorName: String?,
    /** Milliseconds. */
    val timestamp: Long,
    val storedLocally: Boolean,
    /** Only the author may retire a document for everyone; the daemon refuses anyone else. */
    val canRemoveEverywhere: Boolean,
)

data class CollabDocumentsState(
    val accountId: String = "",
    val conversationId: String = "",
    val documents: List<CollabDocumentRow> = emptyList(),
    val isLoading: Boolean = true,
    val canCreate: Boolean = false,
)

sealed class CollabDocumentsEvent {
    /** Open the editor on a document — after creating it, or when a row is tapped. */
    data class OpenEditor(val accountId: String, val conversationId: String, val documentId: String, val name: String) :
        CollabDocumentsEvent()
    data object CreateFailed : CollabDocumentsEvent()
    data class RemoveFailed(val everywhere: Boolean) : CollabDocumentsEvent()
}

/**
 * The documents a conversation writes together — the reference's `CollabDocumentsFragment` and
 * `CollabDocuments.promptNew`, minus their views.
 *
 * The list is read again rather than kept: a document created on another device arrives as a
 * commit, and every removal — this device's own included — comes back through the daemon's
 * removal signal, so what the author sees is what the peers see.
 */
class CollabDocumentsViewModel(
    private val collaborationService: CollaborationService,
    private val accountService: AccountService,
    private val conversationFacade: ConversationFacade,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ViewModel() {

    private val _state = MutableStateFlow(CollabDocumentsState())
    val state: StateFlow<CollabDocumentsState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<CollabDocumentsEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<CollabDocumentsEvent> = _events.asSharedFlow()

    private var watchers: Job? = null
    private var conversation: Conversation? = null

    private val conversationUri: Uri get() = Uri(Uri.SWARM_SCHEME, _state.value.conversationId)

    /** Start showing [conversationId]'s documents for the current account. */
    fun load(conversationId: String) {
        val accountId = accountService.currentAccount.value?.accountId ?: return
        if (_state.value.conversationId == conversationId && _state.value.accountId == accountId && watchers != null) {
            refresh()
            return
        }
        watchers?.cancel()
        _state.value = CollabDocumentsState(accountId = accountId, conversationId = conversationId)
        val uri = Uri(Uri.SWARM_SCHEME, conversationId)
        conversation = conversationFacade.getConversation(accountId, uri)
        watchers = scope.launch {
            launch {
                // Permissions are reported after the conversation loads, and change with roles.
                conversation?.permissionsFlow?.collect {
                    _state.update { s -> s.copy(canCreate = conversation?.canCreateDocument() == true) }
                } ?: _state.update { it.copy(canCreate = false) }
            }
            launch { collaborationService.listChangesFor(accountId, uri).collect { reload() } }
            reload()
        }
    }

    /** Read the list again, e.g. when the screen comes back into view. */
    fun refresh() {
        if (_state.value.conversationId.isEmpty()) return
        scope.launch { reload() }
    }

    private suspend fun reload() {
        val s = _state.value
        val documents = try {
            collaborationService.documents(s.accountId, Uri(Uri.SWARM_SCHEME, s.conversationId))
        } catch (e: Exception) {
            Log.e(TAG, "documents", e)
            emptyList()
        }
        _state.update { it.copy(documents = documents.map(::toRow), isLoading = false) }
    }

    private fun toRow(document: CollaborativeDocument): CollabDocumentRow {
        val account = accountService.getAccount(_state.value.accountId)
        val author = document.author
        val authorName = author?.let {
            val uri = Uri.fromString(it)
            account?.getContactFromCache(uri)?.displayUsername?.takeIf { n -> n.isNotBlank() } ?: shortId(uri.rawRingId)
        }
        val self = account?.username?.takeIf { it.isNotEmpty() }?.let { Uri.fromString(it).rawRingId }
        return CollabDocumentRow(
            id = document.id,
            name = document.name,
            authorName = authorName,
            timestamp = document.timestamp * 1000L,
            storedLocally = document.storedLocally,
            canRemoveEverywhere = author != null && self != null && Uri.fromString(author).rawRingId == self,
        )
    }

    /** Create a document named [name] (already defaulted by the screen) and open it. */
    fun create(name: String) {
        val s = _state.value
        if (conversation?.canCreateDocument() != true) {
            _events.tryEmit(CollabDocumentsEvent.CreateFailed)
            return
        }
        scope.launch {
            val documentId = try {
                collaborationService.createDocument(s.accountId, conversationUri, name)
            } catch (e: Exception) {
                Log.e(TAG, "create", e)
                ""
            }
            // An empty id is how the daemon refuses; an editor on it would show a document that
            // cannot exist.
            if (documentId.isEmpty()) {
                _events.emit(CollabDocumentsEvent.CreateFailed)
            } else {
                _events.emit(CollabDocumentsEvent.OpenEditor(s.accountId, s.conversationId, documentId, name))
                reload()
            }
        }
    }

    fun open(row: CollabDocumentRow) {
        val s = _state.value
        _events.tryEmit(CollabDocumentsEvent.OpenEditor(s.accountId, s.conversationId, row.id, row.name))
    }

    /**
     * Nothing is dropped from the list here: the daemon reports every removal, this device's own
     * included, and the list is rebuilt from that.
     */
    fun remove(row: CollabDocumentRow, everywhere: Boolean) {
        val s = _state.value
        scope.launch {
            val removed = try {
                if (everywhere) collaborationService.removeDocument(s.accountId, conversationUri, row.id)
                else collaborationService.removeDocumentLocally(s.accountId, conversationUri, row.id)
            } catch (e: Exception) {
                Log.e(TAG, "remove", e)
                false
            }
            if (!removed) _events.emit(CollabDocumentsEvent.RemoveFailed(everywhere))
        }
    }

    public override fun onCleared() {
        scope.cancel()
        super.onCleared()
    }

    private companion object {
        const val TAG = "CollabDocumentsVM"
        fun shortId(id: String) = if (id.length > 8) id.substring(0, 8) else id
    }
}
