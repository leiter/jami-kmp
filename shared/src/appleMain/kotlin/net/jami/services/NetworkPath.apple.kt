package net.jami.services

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Network.nw_interface_get_name
import platform.Network.nw_path_enumerate_interfaces
import platform.Network.nw_path_t

/** The interface the system prefers for [path] (`en0`, `pdp_ip0`, …), or null if it has none. */
@OptIn(ExperimentalForeignApi::class)
internal fun primaryInterfaceName(path: nw_path_t): String? {
    if (path == null) return null
    var name: String? = null
    // Interfaces come in order of preference, so the first one is enough.
    nw_path_enumerate_interfaces(path) { networkInterface ->
        name = nw_interface_get_name(networkInterface)?.toKString()
        false
    }
    return name
}
