package com.airbridge.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL

/**
 * Automatically locates the physical Wi-Fi Network (TRANSPORT_WIFI without TRANSPORT_VPN)
 * and binds AirBridge's process and sockets to it so LAN traffic bypasses active Android VPNs
 * whenever the VPN allows bypass (e.g. Clash / FlClash / v2rayNG default modes).
 */
object WifiNetworkBinder {
    private const val TAG = "WifiNetworkBinder"

    @Volatile
    var activeWifiNetwork: Network? = null
        private set

    @Volatile
    var isVpnDetected: Boolean = false
        private set

    @Volatile
    var isBoundToWifi: Boolean = false
        private set

    @Suppress("DEPRECATION")
    fun refreshAndBindProcess(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        var foundWifi: Network? = null
        var foundVpn = false

        runCatching {
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    foundVpn = true
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                ) {
                    foundWifi = net
                }
            }
        }

        isVpnDetected = foundVpn
        activeWifiNetwork = foundWifi

        if (foundWifi != null) {
            val bound = runCatching { cm.bindProcessToNetwork(foundWifi) }.getOrDefault(false)
            isBoundToWifi = bound
            Log.i(TAG, "Wi-Fi physical bindProcessToNetwork -> $bound (vpnActive=$foundVpn)")
        } else {
            runCatching { cm.bindProcessToNetwork(null) }
            isBoundToWifi = false
        }
    }

    fun clearProcessBinding(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.bindProcessToNetwork(null) }
        isBoundToWifi = false
    }

    fun bindSocketToWifi(socket: Socket) {
        val wifi = activeWifiNetwork ?: return
        runCatching { wifi.bindSocket(socket) }
    }

    fun bindDatagramToWifi(socket: DatagramSocket) {
        val wifi = activeWifiNetwork ?: return
        runCatching { wifi.bindSocket(socket) }
    }

    fun openLanConnection(url: URL): HttpURLConnection {
        val wifi = activeWifiNetwork
        if (wifi != null) {
            val conn = runCatching { wifi.openConnection(url) as? HttpURLConnection }.getOrNull()
            if (conn != null) return conn
        }
        return url.openConnection() as HttpURLConnection
    }
}
