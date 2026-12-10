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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.jami.model.AccountConfig
import net.jami.model.ConfigKey
import net.jami.testHardwareService
import net.jami.ui.platform.CollabEditorPage
import net.jami.ui.platform.jsString
import net.jami.ui.viewmodel.CollabEditorViewModel
import net.jami.ui.viewmodel.DocumentFont
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class CollabEditorViewModelTest {

    private companion object {
        const val ME = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val KEY = "acc1:conv1:doc1"
    }

    /** Records what the view model asks of the page, and answers `fonts`. */
    private class FakePage : CollabEditorPage {
        val calls = mutableListOf<Pair<String, List<String>>>()
        override fun call(function: String, vararg args: String) {
            calls += function to args.toList()
        }
        override fun ask(function: String, vararg args: String, then: (String?) -> Unit) {
            calls += function to args.toList()
            if (function == "fonts") then(jsString("""[{"id":"serif","family":"Serif"}]"""))
        }
        fun of(function: String) = calls.filter { it.first == function }.map { it.second }
    }

    private class Env(val vm: CollabEditorViewModel, val stub: StubDaemonBridge, val collab: CollaborationService, val page: FakePage)

    private fun TestScope.setUp(state: ByteArray = byteArrayOf(1, 2, 3), author: String = ME): Env {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI,
            ConfigKey.ACCOUNT_USERNAME.key to ME,
        )
        val accounts = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()))
        accounts.loadAccounts()
        stub.collabState[KEY] = state
        stub.collabDocuments["acc1:conv1"] = mutableListOf(mapOf("id" to "doc1", "displayName" to "Plan", "author" to author))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val collab = CollaborationService(stub, accounts, dispatcher)
        val vm = CollabEditorViewModel(collab, accounts, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), dispatcher)
        val page = FakePage()
        vm.attachPage(page)
        return Env(vm, stub, collab, page)
    }

    private fun b64(vararg bytes: Byte) = Base64.Default.encode(bytes)

    @Test
    fun opensOnceThePageIsReadyAndSeedsTheReplica() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        advanceUntilIdle()
        assertTrue(env.stub.collabOpen.isEmpty(), "nothing is opened before the page can take it")

        env.vm.onReady()
        advanceUntilIdle()
        assertEquals(setOf(KEY), env.stub.collabOpen)
        assertEquals(listOf(listOf(jsString(b64(1, 2, 3)))), env.page.of("applyUpdate"))
        assertFalse(env.vm.state.value.isLoading)
        assertEquals(listOf(DocumentFont("serif", "Serif")), env.vm.state.value.fonts)
        assertTrue(env.vm.state.value.canRename, "the author may rename")
    }

    @Test
    fun anEmptyStateIsARefusalNotAnEmptyDocument() = runTest {
        val env = setUp(state = ByteArray(0))
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
        assertTrue(env.vm.state.value.openFailed)
        assertTrue(env.page.of("applyUpdate").isEmpty())
    }

    @Test
    fun localEditsBeforeTheDocumentIsReadAreHeldThenSentInOrder() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        // The page reports its empty start state before the document was read.
        env.vm.onUpdate(b64(9))
        env.vm.onUpdate(b64(8))
        runCurrent()
        assertTrue(env.stub.collabAppliedUpdates.isEmpty(), "an empty replica's state must not be broadcast early")

        env.vm.onReady()
        advanceUntilIdle()
        env.vm.onUpdate(b64(7))
        advanceUntilIdle()
        assertEquals(listOf(listOf<Byte>(9), listOf<Byte>(8), listOf<Byte>(7)), env.stub.collabAppliedUpdates.map { it.second.toList() })
    }

    @Test
    fun remoteUpdatesReachThePageAndEmptyNoticesDoNot() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
        env.collab.onDocumentUpdate("acc1", "conv1", "doc1", byteArrayOf(4))
        env.collab.onDocumentUpdate("acc1", "conv1", "doc1", ByteArray(0))
        env.collab.onDocumentUpdate("acc1", "conv1", "other", byteArrayOf(5))
        advanceUntilIdle()
        assertEquals(listOf(jsString(b64(1, 2, 3)), jsString(b64(4))), env.page.of("applyUpdate").map { it.single() })
    }

    @Test
    fun participantsCountPeopleNotCarets() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
        val bob = "b".repeat(40)
        env.collab.onAwarenessChanged("acc1", "conv1", "doc1", bob, 1L, """{"p":1,"a":1}""")
        env.collab.onAwarenessChanged("acc1", "conv1", "doc1", bob, 2L, """{"p":2,"a":2}""")
        advanceUntilIdle()
        assertEquals(1, env.vm.state.value.othersEditing, "one person on two devices is one person")
        assertEquals(2, env.page.of("applyAwareness").size)

        env.collab.onParticipantLeft("acc1", "conv1", "doc1", bob, 1L)
        env.collab.onParticipantLeft("acc1", "conv1", "doc1", bob, 2L)
        advanceUntilIdle()
        assertEquals(0, env.vm.state.value.othersEditing)
        assertEquals(listOf(listOf(jsString(bob), "1"), listOf(jsString(bob), "2")), env.page.of("removeCursor"))
    }

    @Test
    fun theCaretIsThrottledAndItsLastPlaceKept() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
        for (i in 0 until 10) env.vm.onAwareness("""{"p":$i,"a":$i}""")
        runCurrent()
        advanceTimeBy(CollabEditorViewModel.AWARENESS_INTERVAL_MS + 1)
        runCurrent()
        assertEquals(listOf("""{"p":9,"a":9}"""), env.stub.collabAwareness.map { it.second })
    }

    @Test
    fun theSelectionLightsUpTheToolbar() = runTest {
        val env = setUp()
        env.vm.onSelection("""{"formats":{"bold":true,"list":"bullet","header":2,"size":14,"align":"center","link":"https://x"},"defaultSize":12}""")
        advanceUntilIdle()
        val f = env.vm.state.value.formats
        assertTrue(f.bold)
        assertFalse(f.italic)
        assertEquals("bullet", f.list)
        assertEquals(2, f.header)
        assertEquals(14.0, f.size)
        assertEquals("center", f.align)
        assertEquals("https://x", f.link)
        assertEquals(12, f.defaultSize)

        env.vm.onSelection("not json")
        advanceUntilIdle()
        assertTrue(env.vm.state.value.formats.bold, "garbage leaves the toolbar alone")
    }

    @Test
    fun toolbarCallsAreQuotedForThePage() = runTest {
        val env = setUp()
        env.vm.toggle("bold")
        env.vm.setAlign("")
        env.vm.setLink(" https://a\"b ")
        env.vm.setSize(0)
        assertEquals(
            listOf(
                "toggle" to listOf("\"bold\""),
                "setAlign" to listOf("\"left\""),
                "setLink" to listOf("\"https://a\\\"b\""),
                "setSize" to listOf("0"),
            ),
            env.page.calls,
        )
    }

    @Test
    fun aRemovalIsReportedOnceAndRenamesRetitle() = runTest {
        val env = setUp(author = "b".repeat(40))
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
        assertFalse(env.vm.state.value.canRename, "only the author may rename")
        env.collab.onDocumentRenamed("acc1", "conv1", "doc1", "Minutes")
        env.collab.onDocumentRemoved("acc1", "conv1", "doc1", false)
        env.collab.onDocumentRemoved("acc1", "conv1", "doc1", true)
        advanceUntilIdle()
        assertEquals("Minutes", env.vm.state.value.documentName)
        assertEquals(false, env.vm.state.value.removedEverywhere, "the first removal is the one told")
    }

    @Test
    fun anAttachmentIsServedOnlyOnceItArrivedAndArrivalsReachThePage() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
        assertNull(env.vm.attachment("att9"))
        env.stub.collabAttachments["$KEY:att9"] = byteArrayOf(0x89.toByte(), 'P'.code.toByte())
        assertContentEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte()), env.vm.attachment("att9"))
        env.collab.onAttachmentAdded("acc1", "conv1", "doc1", "att9")
        advanceUntilIdle()
        assertEquals(listOf(listOf(jsString("att9"))), env.page.of("attachmentAdded"))
    }

    @Test
    fun leavingClosesWhatWasOpened() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
        assertEquals(setOf(KEY), env.stub.collabOpen)
        env.vm.onCleared()
        advanceUntilIdle()
        assertTrue(env.stub.collabOpen.isEmpty(), "an editing session left open in the daemon is a leak")
    }

    @Test
    fun leavingBeforeOpeningClosesNothing() = runTest {
        val env = setUp()
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onCleared()
        advanceUntilIdle()
        assertTrue(env.stub.collabOpen.isEmpty())
    }
}
