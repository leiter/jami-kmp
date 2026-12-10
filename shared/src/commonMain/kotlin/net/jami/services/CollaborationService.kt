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
package net.jami.services

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import net.jami.model.CollaborativeDocument
import net.jami.model.CollaborativeVersion
import net.jami.model.ConversationPermission
import net.jami.model.Uri

/**
 * Client side of the daemon's collaborative editing API.
 *
 * The daemon never hands out text: a document's content only ever crosses this boundary as
 * opaque Y-CRDT updates, which the editor merges into its own replica. This service is therefore
 * a thin, byte-faithful transport, plus the document metadata a conversation needs to list what
 * can be opened.
 *
 * A conversation is named by its [Uri] rather than by a string, because the daemon only accepts
 * the bare hexadecimal id: the "swarm:" form is rejected silently, and both forms are strings.
 *
 * Ported from libjamiclient `CollaborationService.kt`: Rx `Single`/`Completable` become suspend
 * functions run on [ioDispatcher], the `PublishSubject`s become [SharedFlow]s.
 */
class CollaborationService(
    private val daemonBridge: DaemonBridgeApi,
    private val accountService: AccountService,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    /** A Y-CRDT update for a document. */
    class DocumentUpdate(
        val accountId: String,
        val conversationId: String,
        val documentId: String,
        val update: ByteArray,
    )
    // Identity equality, deliberately not a data class: two updates are never interchangeable
    // even when their bytes coincide, and comparing megabyte payloads to find that out is waste.

    /** A collaborator's ephemeral state (cursor, selection) for a document. */
    data class AwarenessUpdate(
        val accountId: String,
        val conversationId: String,
        val documentId: String,
        val peerId: String,
        val clientId: Long,
        val state: String,
    )

    /** A collaborator stopped editing a document. */
    data class ParticipantLeft(
        val accountId: String,
        val conversationId: String,
        val documentId: String,
        val peerId: String,
        val clientId: Long,
    )

    data class DocumentRenamed(
        val accountId: String,
        val conversationId: String,
        val documentId: String,
        val name: String,
    )

    data class AttachmentAdded(
        val accountId: String,
        val conversationId: String,
        val documentId: String,
        val attachmentId: String,
    )

    /** A document is no longer held here. */
    data class DocumentRemoved(
        val accountId: String,
        val conversationId: String,
        val documentId: String,
        /**
         * True when its author retired it for every member, and nothing brings it back. False
         * when this device alone dropped it: the others keep it, and opening it fetches it back.
         */
        val everywhere: Boolean,
    )

    /** No download of the document is in progress any more. */
    data class DocumentReplicated(
        val accountId: String,
        val conversationId: String,
        val documentId: String,
        /** Whether the document is now held here (possibly still empty). */
        val stored: Boolean,
    )

    // Fed from the daemon's own thread. tryEmit() into an unbounded buffer neither blocks the
    // daemon nor runs a subscriber on its thread (the reference's observeOn(io) hand-off), never
    // drops an update while someone is collecting, and keeps the daemon's order — which
    // launching a coroutine per event would not. With no collector, an event goes nowhere, as
    // with the reference's PublishSubject.
    private fun <T> eventFlow() = MutableSharedFlow<T>(extraBufferCapacity = Int.MAX_VALUE)

    private val _documentUpdates = eventFlow<DocumentUpdate>()
    private val _awarenessUpdates = eventFlow<AwarenessUpdate>()
    private val _participantsLeft = eventFlow<ParticipantLeft>()
    private val _documentsRenamed = eventFlow<DocumentRenamed>()
    private val _attachmentsAdded = eventFlow<AttachmentAdded>()
    private val _documentsRemoved = eventFlow<DocumentRemoved>()
    private val _documentsReplicated = eventFlow<DocumentReplicated>()

    val documentUpdates: SharedFlow<DocumentUpdate> = _documentUpdates.asSharedFlow()
    val awarenessUpdates: SharedFlow<AwarenessUpdate> = _awarenessUpdates.asSharedFlow()
    val participantsLeft: SharedFlow<ParticipantLeft> = _participantsLeft.asSharedFlow()
    val documentsRenamed: SharedFlow<DocumentRenamed> = _documentsRenamed.asSharedFlow()
    val attachmentsAdded: SharedFlow<AttachmentAdded> = _attachmentsAdded.asSharedFlow()
    val documentsRemoved: SharedFlow<DocumentRemoved> = _documentsRemoved.asSharedFlow()
    val documentsReplicated: SharedFlow<DocumentReplicated> = _documentsReplicated.asSharedFlow()

    private fun matches(a: String, c: String, d: String, accountId: String, conversation: Uri, documentId: String) =
        a == accountId && c == conversation.rawRingId && d == documentId

    /** Updates for one open document, the form an editor subscribes to. */
    fun updatesFor(accountId: String, conversation: Uri, documentId: String): Flow<ByteArray> =
        documentUpdates
            .filter { matches(it.accountId, it.conversationId, it.documentId, accountId, conversation, documentId) }
            // An empty payload only says that a closed replica changed. It has no CRDT update for
            // an open editor to merge.
            .filter { it.update.isNotEmpty() }
            .map { it.update }

    fun awarenessFor(accountId: String, conversation: Uri, documentId: String): Flow<AwarenessUpdate> =
        awarenessUpdates.filter { matches(it.accountId, it.conversationId, it.documentId, accountId, conversation, documentId) }

    fun departuresFor(accountId: String, conversation: Uri, documentId: String): Flow<ParticipantLeft> =
        participantsLeft.filter { matches(it.accountId, it.conversationId, it.documentId, accountId, conversation, documentId) }

    fun attachmentsFor(accountId: String, conversation: Uri, documentId: String): Flow<String> =
        attachmentsAdded
            .filter { matches(it.accountId, it.conversationId, it.documentId, accountId, conversation, documentId) }
            .map { it.attachmentId }

    /** Removals of one document; the value tells the two removals apart. */
    fun removalsFor(accountId: String, conversation: Uri, documentId: String): Flow<Boolean> =
        documentsRemoved
            .filter { matches(it.accountId, it.conversationId, it.documentId, accountId, conversation, documentId) }
            .map { it.everywhere }

    fun renamesFor(accountId: String, conversation: Uri, documentId: String): Flow<String> =
        documentsRenamed
            .filter { matches(it.accountId, it.conversationId, it.documentId, accountId, conversation, documentId) }
            .map { it.name }

    /**
     * Anything that changes the list of documents in a conversation, for a screen listing them:
     * a rename, a removal, a finished fetch, or a change while closed (empty update).
     */
    fun listChangesFor(accountId: String, conversation: Uri): Flow<Unit> {
        val raw = conversation.rawRingId
        return kotlinx.coroutines.flow.merge(
            documentsRenamed.filter { it.accountId == accountId && it.conversationId == raw }.map { },
            documentsRemoved.filter { it.accountId == accountId && it.conversationId == raw }.map { },
            documentsReplicated.filter { it.accountId == accountId && it.conversationId == raw }.map { },
        )
    }

    /**
     * Announce a new document in a conversation.
     * @return its id, empty when the daemon refused to create it.
     * @throws net.jami.model.ConversationPermissionException without the createDocument grant.
     */
    suspend fun createDocument(
        accountId: String,
        conversation: Uri,
        name: String,
        mimeType: String = CollaborativeDocument.MIME_RICH_TEXT,
    ): String {
        accountService.getAccount(accountId)?.getSwarm(conversation.rawRingId)
            ?.requirePermission(ConversationPermission.CreateDocument)
        return onDaemon { daemonBridge.createCollaborativeDocument(accountId, conversation.rawRingId, name, mimeType) }
    }

    /**
     * Start an editing session and get the whole document as one Y-CRDT update, to seed a fresh
     * replica. Must be paired with [closeDocument].
     */
    suspend fun openDocument(accountId: String, conversation: Uri, documentId: String): ByteArray =
        onDaemon { daemonBridge.openCollaborativeDocument(accountId, conversation.rawRingId, documentId) }

    suspend fun closeDocument(accountId: String, conversation: Uri, documentId: String) =
        onDaemon { daemonBridge.closeCollaborativeDocument(accountId, conversation.rawRingId, documentId) }

    /**
     * Retire a document for every member and every device. Only its author can: the removal is
     * an edition of the announcement, and the swarm takes an edition only from the author of what
     * it edits. True says the removal was committed; [documentsRemoved] says it was applied.
     */
    suspend fun removeDocument(accountId: String, conversation: Uri, documentId: String): Boolean =
        onDaemon { daemonBridge.removeCollaborativeDocument(accountId, conversation.rawRingId, documentId) }

    /**
     * Drop a document from this device alone. Any member may, on any document: nothing is said
     * to the conversation. It stays listed with [CollaborativeDocument.storedLocally] false.
     */
    suspend fun removeDocumentLocally(accountId: String, conversation: Uri, documentId: String): Boolean =
        onDaemon { daemonBridge.removeCollaborativeDocumentLocally(accountId, conversation.rawRingId, documentId) }

    /** Broadcast a local edit: a Y-CRDT update, lib0 v1 encoding. */
    suspend fun applyUpdate(accountId: String, conversation: Uri, documentId: String, update: ByteArray) =
        onDaemon { daemonBridge.applyCollaborativeUpdate(accountId, conversation.rawRingId, documentId, update) }

    suspend fun documentState(accountId: String, conversation: Uri, documentId: String): ByteArray =
        onDaemon { daemonBridge.collaborativeDocumentState(accountId, conversation.rawRingId, documentId) }

    /**
     * Publish this device's ephemeral state for a document. The daemon relays it untouched; the
     * editors use `{"p":<caret>,"a":<anchor>}` in UTF-16 code units. Empty withdraws the cursor.
     */
    suspend fun setAwareness(accountId: String, conversation: Uri, documentId: String, state: String) =
        onDaemon { daemonBridge.setCollaborativeAwareness(accountId, conversation.rawRingId, documentId, state) }

    suspend fun setName(accountId: String, conversation: Uri, documentId: String, name: String) =
        onDaemon { daemonBridge.setCollaborativeDocumentName(accountId, conversation.rawRingId, documentId, name) }

    suspend fun name(accountId: String, conversation: Uri, documentId: String): String =
        onDaemon { daemonBridge.collaborativeDocumentName(accountId, conversation.rawRingId, documentId) }

    /** Every document announced in a conversation, newest first. */
    suspend fun documents(accountId: String, conversation: Uri): List<CollaborativeDocument> =
        onDaemon {
            daemonBridge.getCollaborativeDocuments(accountId, conversation.rawRingId)
                .mapNotNull { CollaborativeDocument.fromNative(it) }
        }

    /** Checkpoints of a document, newest first. [max] 0 for the whole history. */
    suspend fun history(accountId: String, conversation: Uri, documentId: String, max: Int = 0): List<CollaborativeVersion> =
        onDaemon {
            daemonBridge.getCollaborativeDocumentHistory(accountId, conversation.rawRingId, documentId, max)
                .mapNotNull { CollaborativeVersion.fromNative(it) }
        }

    /** The document as it stood at a checkpoint, as a Y-CRDT update. */
    suspend fun stateAt(accountId: String, conversation: Uri, documentId: String, commitId: String): ByteArray =
        onDaemon { daemonBridge.collaborativeDocumentStateAt(accountId, conversation.rawRingId, documentId, commitId) }

    /** Store bytes in the document's repository; the id to reference, empty on refusal. */
    suspend fun addAttachment(accountId: String, conversation: Uri, documentId: String, data: ByteArray): String =
        onDaemon { daemonBridge.addCollaborativeAttachment(accountId, conversation.rawRingId, documentId, data) }

    /** An attachment's bytes, empty until they arrive; [attachmentsFor] says when to ask again. */
    suspend fun attachment(accountId: String, conversation: Uri, documentId: String, attachmentId: String): ByteArray =
        onDaemon { daemonBridge.collaborativeAttachment(accountId, conversation.rawRingId, documentId, attachmentId) }

    /**
     * [attachment], blocking the caller. Only for the editor page's resource requests, which
     * arrive on a WebView thread that must answer synchronously and has nowhere to put a late
     * answer; everything else uses the suspending form.
     */
    fun attachmentBlocking(accountId: String, conversation: Uri, documentId: String, attachmentId: String): ByteArray =
        daemonBridge.collaborativeAttachment(accountId, conversation.rawRingId, documentId, attachmentId)

    // ---- From the daemon (via DaemonCallbacksImpl), on the daemon's own thread ----

    fun onDocumentUpdate(accountId: String, conversationId: String, documentId: String, update: ByteArray) {
        _documentUpdates.tryEmit(DocumentUpdate(accountId, conversationId, documentId, update))
    }

    fun onAwarenessChanged(accountId: String, conversationId: String, documentId: String, peerId: String, clientId: Long, state: String) {
        _awarenessUpdates.tryEmit(AwarenessUpdate(accountId, conversationId, documentId, peerId, clientId, state))
    }

    fun onParticipantLeft(accountId: String, conversationId: String, documentId: String, peerId: String, clientId: Long) {
        _participantsLeft.tryEmit(ParticipantLeft(accountId, conversationId, documentId, peerId, clientId))
    }

    fun onDocumentRenamed(accountId: String, conversationId: String, documentId: String, name: String) {
        _documentsRenamed.tryEmit(DocumentRenamed(accountId, conversationId, documentId, name))
    }

    fun onAttachmentAdded(accountId: String, conversationId: String, documentId: String, attachmentId: String) {
        _attachmentsAdded.tryEmit(AttachmentAdded(accountId, conversationId, documentId, attachmentId))
    }

    fun onDocumentRemoved(accountId: String, conversationId: String, documentId: String, everywhere: Boolean) {
        _documentsRemoved.tryEmit(DocumentRemoved(accountId, conversationId, documentId, everywhere))
    }

    fun onDocumentReplicated(accountId: String, conversationId: String, documentId: String, stored: Boolean) {
        _documentsReplicated.tryEmit(DocumentReplicated(accountId, conversationId, documentId, stored))
    }

    private suspend fun <T> onDaemon(block: () -> T): T = withContext(ioDispatcher) { block() }
}
