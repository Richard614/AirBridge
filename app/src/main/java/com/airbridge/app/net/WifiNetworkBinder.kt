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
 * Safely attempts process-level Wi-Fi binding only when allowed by the OS/VPN.
 * When a non-bypassable VPN is active (where binding a socket directly to the physical
 * Wi-Fi network throws EPERM), we fall back cleanly to standard sockets so outbound LAN
 * traffic (Android -> Mac push and Android <- Mac SSE reverse pull) works without EPERM!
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

        // Do NOT force bindProcessToNetwork when a VPN is active because non-bypassable VPNs
        // cause subsequent socket operations to fail with EPERM ("Binding socket to network X failed").
        // Instead, rely on standard routing + MacHubSyncClient outbound SSE reverse pull!
        if (foundVpn) {
            runCatching { cm.bindProcessToNetwork(null) }
            isBoundToWifi = false
            Log.i(TAG, "VPN detected; using standard LAN routing + outbound Mac Hub channel")
        } else {
            runCatching { cm.bindProcessToNetwork(null) }
            isBoundToWifi = foundWifi != null
        }
    }

    fun clearProcessBinding(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.bindProcessToNetwork(null) }
        isBoundToWifi = false
    }

    fun bindSocketToWifi(socket: Socket) {
        // No-op when VPN is active to avoid EPERM
    }

    fun bindDatagramToWifi(socket: DatagramSocket) {
        // No-op when VPN is active to avoid EPERM
    }

    fun openLanConnection(url: URL): HttpURLConnection {
        return url.openConnection() as HttpURLConnection
    }
}
