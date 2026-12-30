package net.jami.services

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkPathTrackerTest {
    private val tracker = NetworkPathTracker()

    @Test
    fun firstOnlinePathIsNotAChange() {
        assertFalse(tracker.update(true, WIFI))
    }

    @Test
    fun startingOfflineIsReported() {
        assertTrue(tracker.update(false, null))
    }

    @Test
    fun switchingInterfaceWhileOnlineIsReportedOnce() {
        tracker.update(true, WIFI)
        assertTrue(tracker.update(true, CELLULAR))
        assertFalse(tracker.update(true, CELLULAR))
        assertTrue(tracker.update(true, WIFI))
    }

    @Test
    fun repeatedPathsAreNotReported() {
        tracker.update(true, WIFI)
        assertFalse(tracker.update(true, WIFI))
        tracker.update(false, null)
        assertFalse(tracker.update(false, null))
    }

    @Test
    fun losingAndRegainingTheSameNetworkIsReportedBothTimes() {
        tracker.update(true, WIFI)
        assertTrue(tracker.update(false, null))
        assertTrue(tracker.update(true, WIFI))
    }

    @Test
    fun comingBackOnAnotherInterfaceIsReportedOnce() {
        tracker.update(true, WIFI)
        tracker.update(false, null)
        assertTrue(tracker.update(true, CELLULAR))
        assertFalse(tracker.update(true, CELLULAR))
    }

    @Test
    fun unknownInterfaceIsNotAChangeAndDoesNotHideTheNextOne() {
        tracker.update(true, WIFI)
        assertFalse(tracker.update(true, null))
        assertFalse(tracker.update(true, WIFI))
        tracker.update(true, null)
        assertTrue(tracker.update(true, CELLULAR))
    }

    private companion object {
        const val WIFI = "en0"
        const val CELLULAR = "pdp_ip0"
    }
}
