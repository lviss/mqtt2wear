package org.mqtt2wear.wear.gomobile

import mqtt2wear.InterfaceProvider
import org.json.JSONArray
import org.json.JSONObject
import java.net.NetworkInterface

/**
 * Supplies network interface info to the embedded Go code via
 * `java.net.NetworkInterface` -- a standard, permitted Java API -- instead of letting Go's tsnet
 * try raw netlink sockets, which Android's SELinux policy denies to regular apps. See
 * `InterfaceProvider`'s doc comment in `/gomobile/mqtt2wear.go` for the full story and the exact
 * JSON shape expected here.
 */
object AndroidInterfaceProvider : InterfaceProvider {

    private const val FLAG_UP = 1
    private const val FLAG_BROADCAST = 2
    private const val FLAG_LOOPBACK = 4
    private const val FLAG_POINT_TO_POINT = 8
    private const val FLAG_MULTICAST = 16

    override fun getInterfaces(): String {
        val result = JSONArray()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result.toString()
        for (ni in interfaces) {
            var flags = 0
            if (runCatching { ni.isUp }.getOrDefault(false)) flags = flags or FLAG_UP
            if (runCatching { ni.isLoopback }.getOrDefault(false)) flags = flags or FLAG_LOOPBACK
            if (runCatching { ni.isPointToPoint }.getOrDefault(false)) flags = flags or FLAG_POINT_TO_POINT
            if (runCatching { ni.supportsMulticast() }.getOrDefault(false)) flags = flags or FLAG_MULTICAST
            // Java's NetworkInterface has no direct "supports broadcast" query; a non-loopback,
            // non-point-to-point interface is broadcast-capable in every case this needs to
            // handle (tsnet only cares about distinguishing these for route-table reasoning).
            if (flags and (FLAG_LOOPBACK or FLAG_POINT_TO_POINT) == 0) flags = flags or FLAG_BROADCAST

            val addrs = JSONArray()
            for (ia in ni.interfaceAddresses) {
                val address = ia.address ?: continue
                addrs.put("${address.hostAddress}/${ia.networkPrefixLength}")
            }

            result.put(
                JSONObject().apply {
                    put("name", ni.name)
                    put("index", ni.index)
                    put("mtu", runCatching { ni.mtu }.getOrDefault(0))
                    put("flags", flags)
                    put("addrs", addrs)
                },
            )
        }
        return result.toString()
    }
}
