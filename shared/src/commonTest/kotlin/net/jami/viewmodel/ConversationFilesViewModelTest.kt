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
package net.jami.viewmodel

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.ensurePlatformTestKoin
import net.jami.services.AccountService
import net.jami.services.StubDaemonBridge
import net.jami.services.StubDeviceRuntimeService
import net.jami.ui.viewmodel.ConversationFilesViewModel
import net.jami.ui.viewmodel.FileKind
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The details screen's Files tab, which was an empty placeholder until 2026-12-31 and reported
 * "no documents" whatever the conversation held.
 */
class ConversationFilesViewModelTest {

    @BeforeTest
    fun startPlatformKoin() = ensurePlatformTestKoin()

    private val conversationId = "aa11bb22cc33"

    /** The search result as the daemon returns it: flat, not nested under a `body` map. */
    private fun transfer(id: String, name: String, timestamp: Long, size: Long = 1_000L) = mapOf(
        "id" to id,
        "type" to ConversationFilesViewModel.DATA_TRANSFER_TYPE,
        "author" to "peer",
        "timestamp" to timestamp.toString(),
        "displayName" to name,
        "fileId" to "file_$id",
        "totalSize" to size.toString(),
    )

    private fun searchTaskId(stub: StubDaemonBridge): Long =
        // The stub hands out task ids from 1 and the view model starts exactly one search.
        1L

    /**
     * The end-of-search marker: a batch with an empty conversation id. Every test sends it,
     * because without it the view model is still collecting and `runTest` rightly fails the test
     * for leaving a coroutine running — which is the same reason the tab used to spin forever.
     */
    private fun endSearch(stub: StubDaemonBridge, accountService: AccountService) {
        accountService.onMessagesFound(searchTaskId(stub), TEST_ACCOUNT_ID, "", emptyList())
    }

    private fun setUp(scope: kotlinx.coroutines.CoroutineScope): Triple<StubDaemonBridge, AccountService, ConversationFilesViewModel> {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, scope)
        prepareAccountInService(stub, accountService)
        val vm = ConversationFilesViewModel(accountService, StubDeviceRuntimeService(), scope)
        return Triple(stub, accountService, vm)
    }

    @Test
    fun transfersAreSortedNewestFirstAndClassifiedByExtension() = runTest {
        val (stub, accountService, vm) = setUp(this)
        vm.load(conversationId)
        advanceUntilIdle()

        accountService.onMessagesFound(
            searchTaskId(stub), TEST_ACCOUNT_ID, conversationId,
            listOf(
                transfer("1", "holiday.jpg", 100),
                transfer("2", "clip.mp4", 300),
                transfer("3", "notes.pdf", 200),
                transfer("4", "voice.ogg", 400),
            ),
        )
        endSearch(stub, accountService)
        advanceUntilIdle()

        val files = vm.state.value.files
        assertEquals(listOf("4", "2", "3", "1"), files.map { it.id }, "newest first")
        assertEquals(FileKind.Images, files.first { it.id == "1" }.kind)
        assertEquals(FileKind.Videos, files.first { it.id == "2" }.kind)
        assertEquals(FileKind.Other, files.first { it.id == "3" }.kind)
        assertEquals(FileKind.Audio, files.first { it.id == "4" }.kind)
        // Milliseconds in the UI layer; the daemon counts seconds.
        assertEquals(400_000L, files.first().timestamp)
    }

    /**
     * The daemon reports the end of a search as a result batch with an empty conversation id.
     * Nothing used to act on that: the search flow was a SharedFlow, which cannot complete, so a
     * collector waited for an end that never arrived and the tab span forever on an empty
     * conversation.
     */
    @Test
    fun anEmptyConversationStopsLoading() = runTest {
        val (stub, accountService, vm) = setUp(this)
        vm.load(conversationId)
        advanceUntilIdle()
        assertTrue(vm.state.value.isLoading, "the search is still out")

        endSearch(stub, accountService)
        advanceUntilIdle()

        assertFalse(vm.state.value.isLoading, "the daemon said there is nothing; that is an answer")
        assertTrue(vm.state.value.files.isEmpty())
    }

    /**
     * Results arrive in batches and the daemon may repeat a commit across them. Keyed by id, so
     * a file cannot appear twice in the grid.
     */
    @Test
    fun aRepeatedCommitIsNotListedTwice() = runTest {
        val (stub, accountService, vm) = setUp(this)
        vm.load(conversationId)
        advanceUntilIdle()

        accountService.onMessagesFound(
            searchTaskId(stub), TEST_ACCOUNT_ID, conversationId, listOf(transfer("1", "a.jpg", 100)),
        )
        accountService.onMessagesFound(
            searchTaskId(stub), TEST_ACCOUNT_ID, conversationId,
            listOf(transfer("1", "a.jpg", 100), transfer("2", "b.jpg", 200)),
        )
        endSearch(stub, accountService)
        advanceUntilIdle()

        assertEquals(listOf("2", "1"), vm.state.value.files.map { it.id })
    }

    @Test
    fun theFilterNarrowsTheGridWithoutLosingTheList() = runTest {
        val (stub, accountService, vm) = setUp(this)
        vm.load(conversationId)
        advanceUntilIdle()
        accountService.onMessagesFound(
            searchTaskId(stub), TEST_ACCOUNT_ID, conversationId,
            listOf(
                transfer("1", "a.jpg", 100),
                transfer("2", "b.png", 200),
                transfer("3", "c.pdf", 300),
            ),
        )
        endSearch(stub, accountService)
        advanceUntilIdle()

        vm.setFilter(FileKind.Images)
        assertEquals(listOf("2", "1"), vm.state.value.visibleFiles.map { it.id })
        assertEquals(3, vm.state.value.files.size, "filtering is a view, not a reload")

        vm.setFilter(FileKind.Videos)
        assertTrue(vm.state.value.visibleFiles.isEmpty(), "there are no videos to show")

        vm.setFilter(FileKind.All)
        assertEquals(3, vm.state.value.visibleFiles.size)
    }

    /** A chip for a kind this conversation has none of would only ever select an empty grid. */
    @Test
    fun onlyTheKindsPresentAreOffered() = runTest {
        val (stub, accountService, vm) = setUp(this)
        vm.load(conversationId)
        advanceUntilIdle()
        accountService.onMessagesFound(
            searchTaskId(stub), TEST_ACCOUNT_ID, conversationId,
            listOf(transfer("1", "a.jpg", 100), transfer("2", "c.pdf", 300)),
        )
        endSearch(stub, accountService)
        advanceUntilIdle()

        assertEquals(setOf(FileKind.Images, FileKind.Other), vm.state.value.availableKinds)
    }

    /** A file nobody downloaded has no bytes on this device, so there is nothing to preview. */
    @Test
    fun aTransferWithNoLocalFileHasNoPreview() = runTest {
        val (stub, accountService, vm) = setUp(this)
        vm.load(conversationId)
        advanceUntilIdle()
        accountService.onMessagesFound(
            searchTaskId(stub), TEST_ACCOUNT_ID, conversationId, listOf(transfer("1", "a.jpg", 100)),
        )
        endSearch(stub, accountService)
        advanceUntilIdle()

        val item = vm.state.value.files.single()
        assertEquals(FileKind.Images, item.kind, "it is still known to be a picture")
        assertEquals(null, item.localPath)
        assertFalse(item.hasPreview, "but the grid has no bytes to draw")
    }

    /**
     * The daemon's request token is unsigned 32-bit, and every test above happened to use id 1.
     * On a real device the token observed was 3398562358 — above Int.MAX_VALUE, so while the
     * callback narrowed it to Int it came back negative, matched no pending search, and both the
     * results and the end-of-search marker were dropped. The tab sat on its spinner for ever.
     */
    @Test
    fun aTokenAboveIntRangeStillMatchesItsSearch() = runTest {
        val (stub, accountService, vm) = setUp(this)
        val bigToken = 3_398_562_358L
        assertTrue(bigToken > Int.MAX_VALUE.toLong(), "the point of this test is a token Int cannot hold")
        stub.nextTaskId = bigToken

        vm.load(conversationId)
        advanceUntilIdle()
        accountService.onMessagesFound(
            bigToken, TEST_ACCOUNT_ID, conversationId, listOf(transfer("1", "a.jpg", 100)),
        )
        accountService.onMessagesFound(bigToken, TEST_ACCOUNT_ID, "", emptyList())
        advanceUntilIdle()

        assertEquals(1, vm.state.value.files.size, "the answer to a large-token search was dropped")
        assertFalse(vm.state.value.isLoading, "and its end marker too, so the tab span for ever")
    }

    /** The narrowing that caused it, stated directly: Int cannot carry the daemon's token. */
    @Test
    fun theDaemonsTokenDoesNotSurviveAnInt() {
        val token = 3_398_562_358L
        assertEquals(
            -896_404_938,
            token.toInt(),
            "this is what the callback used to hand back, and why nothing matched",
        )
        assertTrue(token != token.toInt().toLong(), "the round trip through Int loses the token")
    }
}
