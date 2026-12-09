package com.carautohotspot.app.hotspot

import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Checks whether the device Wi-Fi Hotspot (SoftAP) is currently active without root.
 * Uses WifiManager reflection first, then falls back to inspecting active AP network interfaces.
 */
object HotspotStateChecker {

    private val AP_INTERFACE_PREFIXES = listOf(
        "ap0",
        "ap1",
        "swlan",
        "softap",
        "ap_br_wlan",
        "wlan1",
        "wlan2"
    )

    fun isHotspotEnabled(context: Context): Boolean? {
        checkViaWifiManager(context)?.let { return it }
        return checkViaNetworkInterfaces()
    }

    private fun checkViaWifiManager(context: Context): Boolean? {
        return try {
            val wifiManager =
                context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    ?: return null
            val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            method.invoke(wifiManager) as? Boolean
        } catch (_: Throwable) {
            try {
                val wifiManager =
                    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                        ?: return null
                val method = wifiManager.javaClass.getDeclaredMethod("getWifiApState")
                method.isAccessible = true
                val state = method.invoke(wifiManager) as? Int ?: return null
                // WifiManager.WIFI_AP_STATE_ENABLED == 13, WIFI_AP_STATE_ENABLING == 12
                state == 13 || state == 12
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun checkViaNetworkInterfaces(): Boolean? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name?.lowercase() ?: continue
                if (AP_INTERFACE_PREFIXES.any { name.startsWith(it) }) {
                    val hasIpv4 = iface.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
                    if (hasIpv4) return true
                }
            }
            false
        } catch (_: Throwable) {
            null
        }
    }
}
