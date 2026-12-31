package net.jami.ui

import net.jami.model.Account
import net.jami.model.ConfigKey
import net.jami.model.Contact
import net.jami.ui.components.content.PresenceStatus
import net.jami.ui.components.content.toAvatarPresence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The daemon reports presence on three levels and for a long time the UI collapsed them to two,
 * asking `Contact.isOnline` — true for both CONNECTED and AVAILABLE. The visible consequence was
 * that a peer whose device had gone kept a green dot: the daemon dropped it from CONNECTED to
 * AVAILABLE, and nothing on screen changed until the DHT announcement expired minutes later.
 *
 * These pin the distinction itself rather than any one screen, because the bug was never in one
 * screen — every call site flattened it independently.
 */
class PresenceIndicatorTest {

    @Test
    fun aLiveConnectionIsTheOnlyGreenDot() {
        assertEquals(
            PresenceStatus.Online,
            Contact.PresenceStatus.CONNECTED.toAvatarPresence(),
            "a connected peer is the one case that earns the confident dot",
        )
    }

    @Test
    fun anAnnouncedButUnconnectedPeerIsNotShownAsOnline() {
        val announced = Contact.PresenceStatus.AVAILABLE.toAvatarPresence()
        assertEquals(PresenceStatus.Away, announced)
        assertNotEquals(
            PresenceStatus.Online,
            announced,
            "AVAILABLE means 'announced on the DHT', not 'reachable now' — sharing Online's dot is " +
                "what kept a dead peer looking live",
        )
    }

    @Test
    fun anOfflinePeerDrawsNoDot() {
        assertEquals(PresenceStatus.Offline, Contact.PresenceStatus.OFFLINE.toAvatarPresence())
    }

    @Test
    fun theThreeLevelsStayThreeDistinctIndicators() {
        val drawn = Contact.PresenceStatus.entries.map { it.toAvatarPresence() }
        assertEquals(
            drawn.size,
            drawn.distinct().size,
            "two presence levels sharing an indicator is exactly the defect this guards",
        )
    }

    private fun accountWithState(state: String) = Account(
        accountId = "acc1",
        volatileDetails = mutableMapOf(ConfigKey.ACCOUNT_REGISTRATION_STATUS.key to state),
    )

    @Test
    fun ourOwnAccountIsGreenOnlyOnceRegistered() {
        assertEquals(Contact.PresenceStatus.CONNECTED, accountWithState("REGISTERED").presenceStatus)
    }

    @Test
    fun ourOwnAccountShowsTheAmberDotWhileConnecting() {
        assertEquals(
            Contact.PresenceStatus.AVAILABLE,
            accountWithState("TRYING").presenceStatus,
            "a registration in flight is not yet online, and the reference says so with amber",
        )
    }

    @Test
    fun ourOwnAccountIsOfflineWhenUnregistered() {
        assertEquals(Contact.PresenceStatus.OFFLINE, accountWithState("UNREGISTERED").presenceStatus)
    }
}
