package com.example.connectivity

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetworkUtils {

    data class LocalInterfaceInfo(
        val interfaceName: String,
        val ipAddress: String,
        val broadcastAddress: String?
    )

    /**
     * Returns preferred local IPv4 address across wlan, p2p, ap/hotspot, and ethernet (for Android TV).
     */
    fun getLocalIpv4Addresses(): List<LocalInterfaceInfo> {
        val result = mutableListOf<LocalInterfaceInfo>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.orEmpty().lowercase()
                for (ifaceAddr in nif.interfaceAddresses) {
                    val addr = ifaceAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val broadcast = ifaceAddr.broadcast?.hostAddress
                        result.add(LocalInterfaceInfo(name, ip, broadcast))
                    }
                }
            }
        }
        return result.sortedBy { priorityOf(it.interfaceName) }
    }

    fun getBestLocalIp(preferP2p: Boolean = false, preferHotspot: Boolean = false): String? {
        val all = getLocalIpv4Addresses()
        if (all.isEmpty()) return null
        if (preferP2p) {
            all.firstOrNull { it.interfaceName.startsWith("p2p") }?.let { return it.ipAddress }
        }
        if (preferHotspot) {
            all.firstOrNull {
                it.interfaceName.startsWith("ap") ||
                    it.interfaceName.startsWith("swlan") ||
                    it.ipAddress.startsWith("192.168.43.") ||
                    it.ipAddress.startsWith("192.168.49.")
            }?.let { return it.ipAddress }
        }
        return all.first().ipAddress
    }

    fun getBroadcastTargets(): List<InetAddress> {
        val targets = linkedSetOf<String>()
        getLocalIpv4Addresses().forEach { info ->
            if (!info.broadcastAddress.isNullOrBlank()) {
                targets.add(info.broadcastAddress)
            }
        }
        targets.add("255.255.255.255")
        return targets.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
    }

    private fun priorityOf(ifName: String): Int = when {
        ifName.startsWith("wlan") -> 0
        ifName.startsWith("eth") -> 1 // Wired Android TV Ethernet
        ifName.startsWith("p2p") -> 2
        ifName.startsWith("ap") || ifName.startsWith("swlan") -> 3
        else -> 4
    }
}
