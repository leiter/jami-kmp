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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.AccountConfig
import net.jami.model.CollabDocument
import net.jami.model.CollaborativeDocument
import net.jami.model.CollaborativeVersion
import net.jami.model.ConfigKey
import net.jami.model.Conversation
import net.jami.model.ConversationPermission
import net.jami.model.ConversationPermissionException
import net.jami.model.Interaction
import net.jami.model.SwarmMessage
import net.jami.model.Uri
import net.jami.testHardwareService
import net.jami.viewmodel.TEST_ACCOUNT_ID
import net.jami.viewmodel.makeTestServiceStack
import net.jami.viewmodel.prepareAccountInService
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CollaborationServiceTest {

    private val conv = Uri.fromString("swarm:conv1")

    private fun TestScope.serviceScope(): CoroutineScope = CoroutineScope(coroutineContext + SupervisorJob())

    private fun TestScope.setUp(granted: List<ConversationPermission>? = null): Triple<CollaborationService, StubDaemonBridge, Conversation> {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        val accounts = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), serviceScope())
        accounts.loadAccounts()
        val conversation = requireNotNull(accounts.getAccount("acc1")).newSwarm("conv1", Conversation.Mode.InvitesOnly)
        conversation.setPermissions(granted?.map { it.key })
        val service = CollaborationService(stub, accounts, StandardTestDispatcher(testScheduler))
        return Triple(service, stub, conversation)
    }

    // ==================== Models ====================

    @Test
    fun documentMapsParseAsTheReferenceDoes() {
        val doc = assertNotNull(
            CollaborativeDocument.fromNative(
                mapOf("id" to "d1", "displayName" to "Notes", "mimeType" to "text/html", "author" to "alice", "timestamp" to "42")
            )
        )
        assertEquals("Notes", doc.name)
        assertTrue(doc.isRichText)
        assertEquals(42L, doc.timestamp)
        assertTrue(doc.storedLocally, "absent storedLocally means held")

        val dropped = assertNotNull(CollaborativeDocument.fromNative(mapOf("id" to "d2", "storedLocally" to "false")))
        assertFalse(dropped.storedLocally)
        assertEquals(CollaborativeDocument.MIME_PLAIN_TEXT, dropped.mimeType, "no mime falls back to plain text")
        assertNull(dropped.author)

        assertNull(CollaborativeDocument.fromNative(mapOf("displayName" to "no id")))
    }

    @Test
    fun versionMapsParse() {
        val v = assertNotNull(
            CollaborativeVersion.fromNative(mapOf("id" to "c1", "author" to "a", "device" to "dv", "timestamp" to "7", "deltas" to "3"))
        )
        assertEquals(CollaborativeVersion("c1", "a", "dv", 7L, 3), v)
        assertNull(CollaborativeVersion.fromNative(mapOf("id" to "")))
    }

    // ==================== Calls ====================

    @Test
    fun everyCallUsesTheBareConversationId() = runTest {
        val (service, stub) = setUp()
        val id = service.createDocument("acc1", conv, "Notes")
        service.openDocument("acc1", conv, id)
        service.applyUpdate("acc1", conv, id, byteArrayOf(1))
        service.setAwareness("acc1", conv, id, """{"p":0,"a":0}""")
        service.setName("acc1", conv, id, "Renamed")
        service.documents("acc1", conv)
        service.history("acc1", conv, id)
        service.addAttachment("acc1", conv, id, byteArrayOf(9))
        service.closeDocument("acc1", conv, id)

        assertTrue(stub.collabConversationIds.isNotEmpty())
        assertTrue(stub.collabConversationIds.all { it == "conv1" }, "the daemon drops swarm: ids silently: ${stub.collabConversationIds}")
    }

    @Test
    fun createListRenameAndRemove() = runTest {
        val (service, _) = setUp()
        val id = service.createDocument("acc1", conv, "Notes")
        assertEquals(listOf("Notes"), service.documents("acc1", conv).map { it.name })
        assertEquals(CollaborativeDocument.MIME_RICH_TEXT, service.documents("acc1", conv).single().mimeType)

        service.setName("acc1", conv, id, "Minutes")
        assertEquals("Minutes", service.name("acc1", conv, id))

        assertTrue(service.removeDocumentLocally("acc1", conv, id))
        assertFalse(service.documents("acc1", conv).single().storedLocally)

        assertTrue(service.removeDocument("acc1", conv, id))
        assertTrue(service.documents("acc1", conv).isEmpty())
    }

    @Test
    fun creatingNeedsTheGrant() = runTest {
        val (service, stub) = setUp(granted = emptyList())
        assertFailsWith<ConversationPermissionException> { service.createDocument("acc1", conv, "Notes") }
        assertTrue(stub.collabDocuments.isEmpty(), "a refused create never reaches the daemon")
    }

    @Test
    fun creatingWithTheGrantWorks() = runTest {
        val (service, _) = setUp(granted = listOf(ConversationPermission.CreateDocument))
        assertTrue(service.createDocument("acc1", conv, "Notes").isNotEmpty())
    }

    @Test
    fun openSeedsTheReplicaAndCloseEndsTheSession() = runTest {
        val (service, stub) = setUp()
        stub.collabState["acc1:conv1:d1"] = byteArrayOf(1, 2, 3)
        assertContentEquals(byteArrayOf(1, 2, 3), service.openDocument("acc1", conv, "d1"))
        assertEquals(setOf("acc1:conv1:d1"), stub.collabOpen)
        service.closeDocument("acc1", conv, "d1")
        assertTrue(stub.collabOpen.isEmpty())
    }

    @Test
    fun bytesTravelUntouched() = runTest {
        val (service, stub) = setUp()
        val payload = ByteArray(70_000) { (it % 251).toByte() }
        service.applyUpdate("acc1", conv, "d1", payload)
        assertContentEquals(payload, stub.collabAppliedUpdates.single().second)

        val att = service.addAttachment("acc1", conv, "d1", payload)
        assertContentEquals(payload, service.attachment("acc1", conv, "d1", att))
        assertEquals(0, service.attachment("acc1", conv, "d1", "missing").size, "an attachment not here yet is empty")
    }

    @Test
    fun historyHonoursMaxAndStateAtReadsACheckpoint() = runTest {
        val (service, stub) = setUp()
        stub.collabHistory["acc1:conv1:d1"] = listOf(
            mapOf("id" to "c2", "timestamp" to "2"), mapOf("id" to "c1", "timestamp" to "1"),
        )
        stub.collabStateAt["acc1:conv1:d1:c1"] = byteArrayOf(5)
        assertEquals(listOf("c2", "c1"), service.history("acc1", conv, "d1").map { it.commitId })
        assertEquals(listOf("c2"), service.history("acc1", conv, "d1", max = 1).map { it.commitId })
        assertContentEquals(byteArrayOf(5), service.stateAt("acc1", conv, "d1", "c1"))
    }

    // ==================== Events, through the real callback routing ====================

    @Test
    fun eventsArriveFilteredPerDocumentAndInOrder() = runTest {
        val scope = serviceScope()
        val stack = makeTestServiceStack(scope = scope)
        prepareAccountInService(stack.stub, stack.accountService)
        val service = CollaborationService(stack.stub, stack.accountService)
        val callbacks = DaemonCallbacksImpl(
            stack.accountService, stack.callService, stack.contactService, stack.conversationFacade,
            PeerServicesService(stack.stub), CertificateService(stack.stub), service, scope,
        )
        val c = Uri.fromString("swarm:c1")

        val updates = mutableListOf<List<Byte>>()
        val removals = mutableListOf<Boolean>()
        val attachments = mutableListOf<String>()
        val renames = mutableListOf<String>()
        val awareness = mutableListOf<String>()
        val departures = mutableListOf<Long>()
        service.updatesFor(TEST_ACCOUNT_ID, c, "d1").onEach { updates += it.toList() }.launchIn(scope)
        service.removalsFor(TEST_ACCOUNT_ID, c, "d1").onEach { removals += it }.launchIn(scope)
        service.attachmentsFor(TEST_ACCOUNT_ID, c, "d1").onEach { attachments += it }.launchIn(scope)
        service.renamesFor(TEST_ACCOUNT_ID, c, "d1").onEach { renames += it }.launchIn(scope)
        service.awarenessFor(TEST_ACCOUNT_ID, c, "d1").onEach { awareness += it.state }.launchIn(scope)
        service.departuresFor(TEST_ACCOUNT_ID, c, "d1").onEach { departures += it.clientId }.launchIn(scope)
        advanceUntilIdle()

        with(callbacks) {
            for (i in 1..50) onCollaborativeDocumentUpdate(TEST_ACCOUNT_ID, "c1", "d1", byteArrayOf(i.toByte()))
            onCollaborativeDocumentUpdate(TEST_ACCOUNT_ID, "c1", "d1", ByteArray(0)) // closed-replica notice
            onCollaborativeDocumentUpdate(TEST_ACCOUNT_ID, "c1", "other", byteArrayOf(99))
            onCollaborativeDocumentUpdate("otherAccount", "c1", "d1", byteArrayOf(98))
            onCollaborativeDocumentRemoved(TEST_ACCOUNT_ID, "c1", "d1", true)
            onCollaborativeAttachmentAdded(TEST_ACCOUNT_ID, "c1", "d1", "att1")
            onCollaborativeDocumentRenamed(TEST_ACCOUNT_ID, "c1", "d1", "New")
            onCollaborativeAwarenessChanged(TEST_ACCOUNT_ID, "c1", "d1", "bob", 7L, """{"p":1,"a":1}""")
            onCollaborativeParticipantLeft(TEST_ACCOUNT_ID, "c1", "d1", "bob", 7L)
        }
        advanceUntilIdle()

        assertEquals((1..50).map { listOf(it.toByte()) }, updates, "every update, in order, no empty notice, nothing foreign")
        assertEquals(listOf(true), removals)
        assertEquals(listOf("att1"), attachments)
        assertEquals(listOf("New"), renames)
        assertEquals(listOf("""{"p":1,"a":1}"""), awareness)
        assertEquals(listOf(7L), departures)
    }

    @Test
    fun listChangesCoverRenameRemovalAndReplication() = runTest {
        val scope = serviceScope()
        val (service, _) = setUp()
        var changes = 0
        service.listChangesFor("acc1", conv).onEach { changes++ }.launchIn(scope)
        advanceUntilIdle()
        service.onDocumentRenamed("acc1", "conv1", "d1", "x")
        service.onDocumentRemoved("acc1", "conv1", "d1", false)
        service.onDocumentReplicated("acc1", "conv1", "d1", true)
        service.onDocumentRenamed("acc1", "elsewhere", "d1", "x")
        advanceUntilIdle()
        assertEquals(3, changes)
    }

    // ==================== The announcement in the conversation ====================

    @Test
    fun aCollabCommitBecomesADocumentAnnouncement() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to "RING", ConfigKey.ACCOUNT_USERNAME.key to "me")
        stub.conversations["acc1"] = listOf("conv1")
        stub.conversationInfo["conv1"] = mapOf("mode" to "2")
        stub.conversationMembers["conv1"] = listOf("me", "bob", "carol").map { mapOf("uri" to it, "role" to "member") }
        val stack = makeTestServiceStack(stub, serviceScope())
        stack.accountService.loadAccounts()
        advanceUntilIdle()
        stack.conversationFacade.onConversationReady("acc1", "conv1")
        advanceUntilIdle()

        fun collab(id: String, uri: String, author: String) = SwarmMessage(
            id = id, type = CollaborativeDocument.COMMIT_TYPE, linearizedParent = "",
            body = mapOf("author" to author, "uri" to uri, "displayName" to "Plan", "mimeType" to "text/html", "timestamp" to "1"),
        )
        stack.conversationFacade.onSwarmLoaded(
            1L, "acc1", "conv1", listOf(collab("m1", "doc1", "bob"), collab("m2", "", "bob"), collab("m3", "doc2", "me")),
        )
        advanceUntilIdle()

        val conversation = assertNotNull(stack.conversationFacade.getConversation("acc1", conv))
        val incoming = assertIs<CollabDocument>(conversation.getMessage("m1"))
        assertEquals("doc1", incoming.documentId)
        assertEquals("Plan", incoming.name)
        assertEquals(Interaction.InteractionType.COLLAB_DOC, incoming.type)
        assertTrue(incoming.isIncoming)
        val mine = assertIs<CollabDocument>(conversation.getMessage("m3"))
        assertFalse(mine.isIncoming)
        assertFalse(conversation.getMessage("m2") is CollabDocument, "an announcement without an id is not a document")
    }

    @Test
    fun documentPermissionHelpers() = runTest {
        val (_, _, conversation) = setUp(granted = listOf(ConversationPermission.CreateDocument))
        assertTrue(conversation.canCreateDocument())
        assertFalse(conversation.canDeleteDocument())
        assertFalse(conversation.canUpdateDocument())
        assertTrue(conversation.canDeleteMessage(Interaction.InteractionType.COLLAB_DOC), "retirement is not a message deletion")
    }

    @Test
    fun editingAnAnnouncementSkipsTheEditGrant() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        val accounts = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), serviceScope())
        accounts.loadAccounts()
        val swarm = requireNotNull(accounts.getAccount("acc1")).newSwarm("conv1", Conversation.Mode.InvitesOnly)
        swarm.setPermissions(emptyList())
        val announcement = CollabDocument("bob", "acc1", 0L, swarm, "doc1", "Plan", "text/html", true)
        announcement.setSwarmInfo("conv1", "m1", null)
        swarm.addSwarmElement(announcement, false)
        val text = net.jami.model.TextMessage("bob", "acc1", null, swarm, "hi")
        text.setSwarmInfo("conv1", "m2", null)
        swarm.addSwarmElement(text, false)

        accounts.editConversationMessage("acc1", conv, "Renamed", "m1")
        assertFailsWith<ConversationPermissionException> {
            accounts.editConversationMessage("acc1", conv, "edited", "m2")
        }
        assertEquals(1, stub.sentMessages.size, "only the announcement edit went through")
    }
}
