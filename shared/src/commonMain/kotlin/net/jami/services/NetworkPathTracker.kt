package net.jami.services

/**
 * Decides which network path updates the daemon must hear about on iOS and macOS.
 *
 * `nw_path_monitor` reports a path far more often than the network really changes, and
 * `connectivityChanged` is not free: the daemon re-registers the account and drops every DHT
 * operation in flight. So an update counts only when
 *
 * - the device went online or offline, or
 * - it stayed online but traffic moved to another interface, such as Wi-Fi to mobile data. The
 *   path can stay satisfied throughout, so watching online/offline alone misses the switch and
 *   leaves the daemon on sockets bound to the old network.
 *
 * The first path is not a change of interface: it describes the network the daemon has just
 * registered with. It counts only if it says the device is offline, since online is assumed.
 *
 * Moving between two Wi-Fi networks without going offline in between keeps the interface name
 * and is not detected.
 *
 * Not thread-safe: call it from the monitor's queue only.
 */
internal class NetworkPathTracker {
    private var connected = true
    private var interfaceName: String? = null

    /**
     * Records a path and returns whether the daemon must be told.
     *
     * @param primaryInterface the interface the system prefers for this path, or null if unknown.
     *   An unknown interface is never taken for a change.
     */
    fun update(isConnected: Boolean, primaryInterface: String?): Boolean {
        val reachabilityChanged = isConnected != connected
        connected = isConnected
        if (!isConnected || primaryInterface == null) return reachabilityChanged

        val previous = interfaceName
        interfaceName = primaryInterface
        return reachabilityChanged || (previous != null && previous != primaryInterface)
    }
}
