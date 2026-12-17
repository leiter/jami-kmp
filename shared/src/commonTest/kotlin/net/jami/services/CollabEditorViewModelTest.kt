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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import net.jami.ui.viewmodel.CollabEditorMessage
import net.jami.ui.viewmodel.CollabEditorViewModel
import net.jami.ui.viewmodel.ExportFormat
import net.jami.ui.viewmodel.VersionRow
import net.jami.utils.FileUtils
import net.jami.ui.viewmodel.DocumentFont
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class CollabEditorViewModelTest {

    private companion object {
        const val ME = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val KEY = "acc1:conv1:doc1"
        /** Relative to the test's working directory, which both test runs put under the module. */
        const val EXPORT_ROOT = "build/collab-export-test"
    }

    /** Records what the view model asks of the page, and answers `fonts`. */
    private class FakePage : CollabEditorPage {
        val calls = mutableListOf<Pair<String, List<String>>>()
        val answers = mutableMapOf<String, String?>()
        var printed: String? = null
        override fun call(function: String, vararg args: String) {
            calls += function to args.toList()
        }
        override fun ask(function: String, vararg args: String, then: (String?) -> Unit) {
            calls += function to args.toList()
            if (function == "fonts") then(jsString("""[{"id":"serif","family":"Serif"}]"""))
            else if (function in answers) then(answers[function])
        }
        override fun print(jobName: String): Boolean {
            printed = jobName
            return true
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
        val vm = CollabEditorViewModel(
            collab, accounts, CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()), dispatcher,
            deviceRuntimeService = object : DeviceRuntimeService by StubDeviceRuntimeService() {
                override fun getCachePath() = EXPORT_ROOT
            },
        )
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
    fun theSelectedPictureIsTheOneTheToolbarActsOn() = runTest {
        val env = setUp()
        env.vm.onSelection("""{"formats":{},"image":{"id":"att-1","width":260},"defaultSize":12}""")
        advanceUntilIdle()
        assertEquals("att-1", env.vm.state.value.selectedImage?.id)
        assertEquals(260, env.vm.state.value.selectedImage?.width)

        env.vm.deleteImage()
        assertEquals(listOf(emptyList<String>()), env.page.of("deleteImage"))

        // The caret moves on to text: there is no picture to act on any more.
        env.vm.onSelection("""{"formats":{},"image":null,"defaultSize":12}""")
        advanceUntilIdle()
        assertNull(env.vm.state.value.selectedImage)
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

    // ==================== Phase 5: history, images, export ====================

    private fun TestScope.messagesOf(vm: CollabEditorViewModel): List<CollabEditorMessage> {
        val seen = mutableListOf<CollabEditorMessage>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.messages.collect { seen += it } }
        return seen
    }

    private suspend fun TestScope.opened(env: Env) {
        env.vm.start("acc1", "conv1", "doc1", "Plan")
        env.vm.onReady()
        advanceUntilIdle()
    }

    @Test
    fun historyNamesItsAuthorsAndShowsAVersion() = runTest {
        val env = setUp()
        val bob = "b".repeat(40)
        env.stub.collabHistory[KEY] = listOf(
            mapOf("id" to "c2", "author" to bob, "timestamp" to "200", "deltas" to "3"),
            mapOf("id" to "c1", "author" to ME, "timestamp" to "100"),
        )
        env.stub.collabStateAt["$KEY:c1"] = byteArrayOf(7, 7)
        opened(env)
        env.vm.showHistory()
        advanceUntilIdle()
        val rows = assertNotNull(env.vm.state.value.history)
        assertEquals(listOf("c2", "c1"), rows.map { it.commitId })
        assertEquals("bbbbbbbb", rows[0].authorName)
        assertEquals(3, rows[0].deltas)
        assertEquals(200_000L, rows[0].timestamp)
        assertTrue(rows[1].isMe)

        env.vm.showVersion(rows[1])
        advanceUntilIdle()
        assertNull(env.vm.state.value.history)
        assertEquals("c1", env.vm.state.value.shownVersion?.commitId)
        assertEquals(listOf(listOf(jsString(b64(7, 7)))), env.page.of("showVersion"))

        env.vm.leaveVersion()
        assertNull(env.vm.state.value.shownVersion)
        assertEquals(1, env.page.of("leaveVersion").size)
    }

    @Test
    fun anEmptyHistorySaysSo() = runTest {
        val env = setUp()
        val messages = messagesOf(env.vm)
        opened(env)
        env.vm.showHistory()
        advanceUntilIdle()
        assertNull(env.vm.state.value.history)
        assertEquals(listOf<CollabEditorMessage>(CollabEditorMessage.NoHistory), messages)
    }

    @Test
    fun restoringFollowsThePagesAnswer() = runTest {
        val env = setUp()
        env.stub.collabHistory[KEY] = listOf(mapOf("id" to "c1", "author" to ME, "timestamp" to "100"))
        env.stub.collabStateAt["$KEY:c1"] = byteArrayOf(1)
        val messages = messagesOf(env.vm)
        opened(env)
        val row = VersionRow("c1", null, true, 100_000, 0)

        env.vm.showVersion(row); advanceUntilIdle()
        env.page.answers["restoreVersion"] = null
        env.vm.restoreVersion(); advanceUntilIdle()
        assertEquals(row, env.vm.state.value.shownVersion, "a failed restore keeps the way back")

        env.page.answers["restoreVersion"] = "false"
        env.vm.restoreVersion(); advanceUntilIdle()
        assertNull(env.vm.state.value.shownVersion)

        env.vm.showVersion(row); advanceUntilIdle()
        env.page.answers["restoreVersion"] = "true"
        env.vm.restoreVersion(); advanceUntilIdle()
        assertNull(env.vm.state.value.shownVersion)
        assertEquals(
            listOf(CollabEditorMessage.RestoreFailed, CollabEditorMessage.VersionUnchanged, CollabEditorMessage.VersionRestored),
            messages,
        )
    }

    @Test
    fun anImageIsStoredThenInsertedAndATooLargeOneRefused() = runTest {
        val env = setUp()
        val messages = messagesOf(env.vm)
        opened(env)
        env.vm.attachImage(ByteArray(CollabEditorViewModel.MAX_ATTACHMENT_BYTES + 1), 1, 1)
        advanceUntilIdle()
        assertEquals(listOf<CollabEditorMessage>(CollabEditorMessage.ImageTooLarge), messages)
        assertTrue(env.page.of("insertImage").isEmpty())

        env.vm.attachImage(byteArrayOf(0x89.toByte(), 'P'.code.toByte()), 10, 20)
        advanceUntilIdle()
        val id = env.page.of("insertImage").single()
        assertEquals(listOf("10", "20"), id.drop(1))
        assertTrue(env.stub.collabAttachments.keys.any { it.startsWith("$KEY:") })
    }

    @Test
    fun anExportCarriesItsPicturesAndIsHandedOver() = runTest {
        val env = setUp()
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0, 0, 0, 0, 0)
        env.stub.collabAttachments["$KEY:att1"] = png
        env.page.answers["exportAs"] =
            """{"text":"<img src=\"S0:att1\"> and S0:att1x","attachments":["att1"],"scheme":"S0:"}"""
        val messages = messagesOf(env.vm)
        opened(env)
        env.vm.export(ExportFormat.HTML)
        advanceUntilIdle()
        val share = assertIs<CollabEditorMessage.ShareFile>(messages.single())
        assertTrue(share.path.endsWith("/Plan.html"), share.path)
        val text = assertNotNull(FileUtils.readText(share.path))
        val uri = "data:image/png;base64," + Base64.Default.encode(png)
        assertEquals("<img src=\"$uri\"> and ${uri}x", text)
        assertEquals(listOf(jsString("html"), jsString("Plan"), "[]"), env.page.of("exportAs").single())
        FileUtils.deleteFile(share.path)
    }

    @Test
    fun missingPicturesAreAskedAboutThenLeftOut() = runTest {
        val env = setUp()
        env.page.answers["exportAs"] = """{"text":"x S0:att9","attachments":["att9"],"scheme":"S0:"}"""
        val messages = messagesOf(env.vm)
        opened(env)
        env.vm.export(ExportFormat.MARKDOWN)
        advanceUntilIdle()
        assertEquals(1, env.vm.state.value.missingImages)
        assertTrue(messages.isEmpty())

        env.page.answers["exportAs"] = """{"text":"x","attachments":[],"scheme":"S1:"}"""
        env.vm.exportAnyway()
        advanceUntilIdle()
        assertEquals(0, env.vm.state.value.missingImages)
        assertEquals("""["att9"]""", env.page.of("exportAs").last()[2])
        val share = assertIs<CollabEditorMessage.ShareFile>(messages.single())
        assertTrue(share.path.endsWith("/Plan.md"))
        FileUtils.deleteFile(share.path)
    }

    @Test
    fun aBrokenExportAnswerIsAnError() = runTest {
        val env = setUp()
        env.page.answers["exportAs"] = "null"
        val messages = messagesOf(env.vm)
        opened(env)
        env.vm.export(ExportFormat.TEXT)
        advanceUntilIdle()
        assertEquals(listOf<CollabEditorMessage>(CollabEditorMessage.ExportFailed), messages)
    }

    @Test
    fun pdfIsPrintedUnderTheDocumentsName() = runTest {
        val env = setUp()
        opened(env)
        env.vm.exportToPdf()
        assertEquals("Plan", env.page.printed)
    }

    @Test
    fun picturesAreMatchedLongestNameFirstAndFileNamesCleaned() {
        val out = CollabEditorViewModel.embedPictures(
            mapOf("a" to byteArrayOf(1), "ab" to byteArrayOf(2)),
            "S:ab S:a S:zz",
            "S:",
        )
        assertEquals("data:application/octet-stream;base64,Ag== data:application/octet-stream;base64,AQ== S:zz", out)
        assertEquals("a b.md", CollabEditorViewModel.exportFileName(" a/b ", "md"))
        assertEquals("Document.txt", CollabEditorViewModel.exportFileName("", "txt"))
        assertEquals("%C3%A9%20x", CollabEditorViewModel.uriComponent("é x"))
    }
}
