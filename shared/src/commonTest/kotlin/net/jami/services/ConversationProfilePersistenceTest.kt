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
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import net.jami.model.AccountConfig
import net.jami.model.ConfigKey
import net.jami.testHardwareService
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A group or feed photo set in the details screen showed up there and nowhere else, and was gone
 * after an app restart.
 *
 * The reason was here: both places that read the daemon's `conversationInfos` map took the title
 * out of it and passed `null` for the avatar, so a swarm's photo only ever existed in memory —
 * put there by a live `ConversationProfileUpdated` callback — and nothing reconstructed it at
 * launch. The description was dropped the same way, and a conversation carrying a photo but no
 * title got no profile at all, because the guard tested only the title.
 */
class ConversationProfilePersistenceTest {

    private fun TestScope.serviceScope(): CoroutineScope =
        CoroutineScope(coroutineContext + SupervisorJob())

    private fun TestScope.makeFacade(stub: StubDaemonBridge): Pair<AccountService, ConversationFacade> {
        val scope = serviceScope()
        val accountService = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), scope)
        val callService = CallService(
            stub, accountService,
            net.jami.repository.SettingsRepository(stub, InMemoryClientSettingsStore(), scope), scope,
        )
        val contactService = ContactService(scope, accountService, stub, VCardService(StubDeviceRuntimeService()))
        val facade = ConversationFacade(
            historyService = StubHistoryService(),
            callService = callService,
            accountService = accountService,
            contactService = contactService,
            notificationService = StubNotificationService(),
            hardwareService = testHardwareService(),
            deviceRuntimeService = StubDeviceRuntimeService(),
            preferencesService = StubPreferencesService(),
            daemonBridge = stub,
            settingsRepository = net.jami.repository.SettingsRepository(stub, InMemoryClientSettingsStore(), scope),
            scope = scope,
        )
        return accountService to facade
    }

    private val photo = byteArrayOf(1, 2, 3, 4, 5)

    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    private val photoBase64 = kotlin.io.encoding.Base64.encode(photo)

    private fun stubWithFeed(info: Map<String, String>): StubDaemonBridge = StubDaemonBridge().apply {
        accountIds = listOf(ACCOUNT)
        accountDetails[ACCOUNT] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        conversations[ACCOUNT] = listOf(FEED)
        conversationInfo[FEED] = info
    }

    /** The restart: the daemon still has the photo, so the model must come back with it. */
    @Test
    fun aStoredAvatarIsReadBackWhenConversationsLoad() = runTest {
        val stub = stubWithFeed(
            mapOf("mode" to "5", "title" to "Neighbourhood", "avatar" to photoBase64, "description" to "Local news"),
        )
        val (accountService, facade) = makeFacade(stub)
        accountService.loadAccounts()
        advanceUntilIdle()
        facade.refreshConversations(ACCOUNT)
        advanceUntilIdle()

        val profile = accountService.getAccount(ACCOUNT)?.getSwarm(FEED)?.profileFlow?.value
        assertNotNull(profile, "the feed was not loaded at all")
        assertEquals("Neighbourhood", profile.displayName)
        assertContentEquals(photo, profile.avatar, "the photo used to come back null on every launch")
        assertEquals("Local news", profile.description, "the description was dropped the same way")
    }

    /** A photo with no title: the old guard tested the title alone and skipped the whole profile. */
    @Test
    fun anAvatarWithNoTitleIsStillApplied() = runTest {
        val stub = stubWithFeed(mapOf("mode" to "5", "avatar" to photoBase64))
        val (accountService, facade) = makeFacade(stub)
        accountService.loadAccounts()
        advanceUntilIdle()
        facade.refreshConversations(ACCOUNT)
        advanceUntilIdle()

        val profile = accountService.getAccount(ACCOUNT)?.getSwarm(FEED)?.profileFlow?.value
        assertNotNull(profile)
        assertContentEquals(photo, profile.avatar)
    }

    /** Rubbish in the map must not take the conversation down with it. */
    @Test
    fun anUndecodableAvatarIsIgnoredAndTheTitleSurvives() = runTest {
        val stub = stubWithFeed(mapOf("mode" to "5", "title" to "Neighbourhood", "avatar" to "!!! not base64 !!!"))
        val (accountService, facade) = makeFacade(stub)
        accountService.loadAccounts()
        advanceUntilIdle()
        facade.refreshConversations(ACCOUNT)
        advanceUntilIdle()

        val profile = accountService.getAccount(ACCOUNT)?.getSwarm(FEED)?.profileFlow?.value
        assertNotNull(profile)
        assertEquals("Neighbourhood", profile.displayName)
        assertEquals(null, profile.avatar)
    }

    /**
     * The conversation list draws the photo, the title and the description, and nothing asked it
     * to look again when any of them changed.
     */
    @Test
    fun aProfileUpdateIsAnnouncedSoTheListCanRedraw() = runTest {
        val stub = stubWithFeed(mapOf("mode" to "5", "title" to "Neighbourhood"))
        val (accountService, facade) = makeFacade(stub)
        accountService.loadAccounts()
        advanceUntilIdle()
        facade.refreshConversations(ACCOUNT)
        advanceUntilIdle()

        // Subscribe first: only ConversationReady is backfilled to late subscribers (see
        // ConversationReadyBackfillTest), and rightly so — "the photo changed" is one-shot.
        // ConversationsViewModel collects from construction, so it is always already listening.
        val collector = async {
            withTimeoutOrNull(5_000) {
                facade.conversationEvents
                    .filterIsInstance<ConversationEvent.ConversationProfileUpdated>()
                    .first()
            }
        }
        runCurrent()

        facade.onConversationProfileUpdated(ACCOUNT, FEED, mapOf("title" to "Neighbourhood", "avatar" to photoBase64))
        advanceUntilIdle()

        val seen = collector.await()
        assertNotNull(seen, "the list was never told, so a new photo stayed invisible there")
        assertEquals(FEED, seen.conversationId)

        val profile = accountService.getAccount(ACCOUNT)?.getSwarm(FEED)?.profileFlow?.value
        assertContentEquals(photo, profile?.avatar)
    }

    private companion object {
        const val ACCOUNT = "acc1"
        const val FEED = "feed0001"
    }
}
