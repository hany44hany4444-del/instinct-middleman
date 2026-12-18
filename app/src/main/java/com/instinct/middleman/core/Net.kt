package com.instinct.middleman.core

import java.net.Inet4Address
import java.net.NetworkInterface

object Net {

    /** First usable IPv4 address of this device, or null when only loopback exists. */
    fun localIpv4(): String? {
        val candidates = mutableListOf<String>()
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        candidates.add(addr.hostAddress ?: continue)
                    }
                }
            }
        }
        return candidates.firstOrNull()
    }
}
