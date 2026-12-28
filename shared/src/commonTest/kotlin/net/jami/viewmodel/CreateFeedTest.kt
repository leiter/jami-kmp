package net.jami.viewmodel

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.services.StubDaemonBridge
import net.jami.services.StubDeviceRuntimeService
import net.jami.ui.viewmodel.NewConversationViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Creating a feed.
 *
 * The case worth pinning down is the retry: a feed exists the moment the daemon returns its id,
 * and naming it is a second step that can fail on its own. A retry that created another feed
 * would leave the user collecting nameless ones — the reference keeps the created id in saved
 * state for exactly this reason.
 */
class CreateFeedTest {

    /** A loaded Jami account and nothing else; a feed needs no contacts to exist. */
    private suspend fun kotlinx.coroutines.test.TestScope.ready(
        stub: StubDaemonBridge,
    ): NewConversationViewModel {
        stub.accountIds = listOf(ACC)
        stub.accountDetails[ACC] = mapOf(
            net.jami.model.ConfigKey.ACCOUNT_TYPE.key to "RING",
            net.jami.model.ConfigKey.ACCOUNT_USERNAME.key to "me",
        )
        val accountService = makeAccountService(stub, this)
        val contactService = makeContactService(stub, accountService, this)
        val callService = makeCallService(stub, accountService, scope = this)
        val facade = makeConversationFacade(stub, accountService, callService, contactService, this)
        accountService.loadAccounts()
        advanceUntilIdle()
        return NewConversationViewModel(
            contactService, facade, accountService, StubDeviceRuntimeService(), callService,
            viewModelScope(),
        )
    }

    @Test
    fun aFeedIsCreatedAndNamed() = runTest {
        val stub = StubDaemonBridge().apply { startFeedConversationResult = "feed1" }
        val vm = ready(stub)

        val id = vm.createFeed("Announcements", "Team news")
        advanceUntilIdle()

        assertEquals("feed1", id)
        assertEquals(1, stub.startFeedConversationCalls)
        assertEquals(
            mapOf("title" to "Announcements", "description" to "Team news"),
            stub.conversationInfo["feed1"],
        )
    }

    @Test
    fun aRetryAfterAFailedNameReusesTheSameFeed() = runTest {
        val stub = StubDaemonBridge().apply {
            startFeedConversationResult = "feed1"
            updateConversationInfoError = IllegalStateException("daemon refused the profile")
        }
        val vm = ready(stub)

        val firstAttempt = vm.createFeed("Announcements")
        advanceUntilIdle()
        assertNull(firstAttempt, "the name did not get written, so creation did not succeed")
        assertEquals(1, stub.startFeedConversationCalls)

        val retry = vm.createFeed("Announcements")
        advanceUntilIdle()

        assertEquals("feed1", retry)
        // The whole point: still one feed, not two.
        assertEquals(1, stub.startFeedConversationCalls)
        assertEquals("Announcements", stub.conversationInfo["feed1"]?.get("title"))
    }

    @Test
    fun anUnnamedFeedIsRefusedWithoutAskingTheDaemon() = runTest {
        val stub = StubDaemonBridge().apply { startFeedConversationResult = "feed1" }
        val vm = ready(stub)

        assertNull(vm.createFeed("   "))
        advanceUntilIdle()
        assertEquals(0, stub.startFeedConversationCalls)
    }

    @Test
    fun aDaemonThatReturnsNoIdIsAFailureNotAnEmptyConversation() = runTest {
        // What the desktop and Apple stubs do. Returning "" as if it were a conversation id would
        // navigate to nothing.
        val stub = StubDaemonBridge().apply { startFeedConversationResult = "" }
        val vm = ready(stub)

        assertNull(vm.createFeed("Announcements"))
        advanceUntilIdle()
    }

    @Test
    fun theEntryPointFollowsThePlatformBridge() = runTest {
        val supported = StubDaemonBridge().apply { supportsFeedCreationResult = true }
        assertTrue(ready(supported).canCreateFeed)

        val unsupported = StubDaemonBridge().apply { supportsFeedCreationResult = false }
        assertEquals(false, ready(unsupported).canCreateFeed)
    }

    @Test
    fun feedNameAndDescriptionAreTrimmed() = runTest {
        val stub = StubDaemonBridge().apply { startFeedConversationResult = "feed1" }
        val vm = ready(stub)

        assertNotNull(vm.createFeed("  Announcements  ", "  Team news  "))
        advanceUntilIdle()
        assertEquals(
            mapOf("title" to "Announcements", "description" to "Team news"),
            stub.conversationInfo["feed1"],
        )
    }

    private companion object {
        const val ACC = "acc1"
    }
}
