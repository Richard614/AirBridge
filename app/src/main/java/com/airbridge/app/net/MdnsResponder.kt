package com.airbridge.app.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.Locale

/**
 * Dual-layer Bonjour / mDNS advertiser so iPhone Safari & iOS Shortcuts can always reach
 * http://<alias>.local:<port> without relying on fragile UDP broadcast scans or remembering changing IPs.
 *
 * Layer 1: RFC 6762 mDNS UDP 224.0.0.251:5353 responder answering A queries for <alias>.local
 * Layer 2: Android system NsdManager registering _http._tcp. service
 */
class MdnsResponder(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val mdnsGroup: InetAddress = InetAddress.getByName("224.0.0.251")
    private val mdnsPort = 5353

    private var multicastLock: WifiManager.MulticastLock? = null
    private var socket: MulticastSocket? = null
    private var listenJob: Job? = null
    private var announceJob: Job? = null

    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null

    @Volatile
    private var targetHost: String = "airbridge.local"

    @Volatile
    private var targetPort: Int = 8765

    @Volatile
    var isResponderActive: Boolean = false
        private set

    fun start(mdnsHost: String, port: Int, deviceName: String) {
        stop()
        targetHost = mdnsHost.lowercase(Locale.US).trimEnd('.')
        targetPort = port

        acquireMulticastLock()
        registerNsdService(deviceName, port)
        startRawMdnsResponder()
    }

    fun stop() {
        isResponderActive = false
        listenJob?.cancel()
        listenJob = null
        announceJob?.cancel()
        announceJob = null
        runCatching { socket?.close() }
        socket = null
        unregisterNsdService()
        releaseMulticastLock()
    }

    fun announceNow() {
        scope.launch(Dispatchers.IO) {
            sendAnnouncement()
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("AirBridgeMdnsLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null
    }

    private fun registerNsdService(deviceName: String, port: Int) {
        runCatching {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsdManager = mgr
            val info = NsdServiceInfo().apply {
                serviceName = "AirBridge-${deviceName.take(20)}"
                serviceType = "_http._tcp."
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    Log.d(TAG, "NSD registered: ${serviceInfo.serviceName}")
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD registration failed: $errorCode")
                }

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            }
            nsdListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun unregisterNsdService() {
        runCatching {
            val listener = nsdListener
            if (listener != null) {
                nsdManager?.unregisterService(listener)
            }
        }
        nsdListener = null
    }

    private fun startRawMdnsResponder() {
        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val ms = MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(mdnsPort))
                    timeToLive = 255
                }
                // Join multicast group on all active Wi-Fi / Hotspot IPv4 interfaces
                joinActiveInterfaces(ms)
                socket = ms
                isResponderActive = true

                // Periodic unsolicited announcements keep iPhone mDNS cache fresh across roaming/sleep
                announceJob = scope.launch(Dispatchers.IO) {
                    while (isActive) {
                        sendAnnouncement()
                        delay(20_000L)
                    }
                }

                val buf = ByteArray(2048)
                while (isActive && !ms.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    ms.receive(packet)
                    handleIncomingPacket(ms, packet.data, packet.length, packet.address, packet.port)
                }
            } catch (e: Exception) {
                Log.w(TAG, "mDNS responder stopped: ${e.message}")
            } finally {
                isResponderActive = false
            }
        }
    }

    private fun joinActiveInterfaces(ms: MulticastSocket) {
        var joinedAny = false
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || !nif.supportsMulticast()) continue
                val hasV4 = nif.inetAddresses.toList().any { it is Inet4Address && !it.isLoopbackAddress }
                if (hasV4) {
                    runCatching {
                        ms.joinGroup(InetSocketAddress(mdnsGroup, mdnsPort), nif)
                        joinedAny = true
                    }
                }
            }
        }
        if (!joinedAny) {
            runCatching {
                @Suppress("DEPRECATION")
                ms.joinGroup(mdnsGroup)
            }
        }
    }

    private fun handleIncomingPacket(
        ms: MulticastSocket,
        data: ByteArray,
        length: Int,
        senderAddress: InetAddress,
        senderPort: Int
    ) {
        if (length < 12) return
        val flags = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        val isResponse = (flags and 0x8000) != 0
        if (isResponse) return // Ignore responses from other peers

        val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
        if (qdCount <= 0) return

        var offset = 12
        var matched = false
        var wantsUnicast = false

        for (i in 0 until qdCount) {
            val (name, nextOffset) = readDnsName(data, length, offset) ?: return
            offset = nextOffset
            if (offset + 4 > length) return
            val qType = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            val qClassRaw = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
            offset += 4

            val normalized = name.lowercase(Locale.US).trimEnd('.')
            if (normalized == targetHost && (qType == 1 || qType == 255)) {
                matched = true
                if ((qClassRaw and 0x8000) != 0) {
                    wantsUnicast = true
                }
            }
        }

        if (!matched) return
        val ipStr = NetworkUtils.getPrimaryIpv4() ?: return
        val response = buildARecordResponse(targetHost, ipStr) ?: return

        runCatching {
            if (wantsUnicast) {
                ms.send(DatagramPacket(response, response.size, senderAddress, senderPort))
            }
            ms.send(DatagramPacket(response, response.size, mdnsGroup, mdnsPort))
        }
    }

    private fun sendAnnouncement() {
        val ms = socket ?: return
        if (ms.isClosed) return
        val ipStr = NetworkUtils.getPrimaryIpv4() ?: return
        val response = buildARecordResponse(targetHost, ipStr) ?: return
        runCatching {
            ms.send(DatagramPacket(response, response.size, mdnsGroup, mdnsPort))
        }
    }

    private fun buildARecordResponse(host: String, ipv4: String): ByteArray? {
        val addrBytes = runCatching { InetAddress.getByName(ipv4).address }.getOrNull() ?: return null
        if (addrBytes.size != 4) return null

        val out = ByteArrayOutputStream(128)
        // Header: ID=0, Flags=0x8400 (Response + Authoritative), QDCOUNT=0, ANCOUNT=1, NSCOUNT=0, ARCOUNT=0
        out.write(byteArrayOf(0x00, 0x00, 0x84.toByte(), 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00))

        // Name labels
        for (label in host.split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(Charsets.UTF_8)
            if (bytes.size > 63) return null
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00) // root terminator

        // TYPE = A (1)
        out.write(byteArrayOf(0x00, 0x01))
        // CLASS = IN (1) + Cache Flush bit (0x8001)
        out.write(byteArrayOf(0x80.toByte(), 0x01))
        // TTL = 60 seconds
        out.write(byteArrayOf(0x00, 0x00, 0x00, 0x3C))
        // RDLENGTH = 4
        out.write(byteArrayOf(0x00, 0x04))
        // RDATA = IPv4 address
        out.write(addrBytes)
        return out.toByteArray()
    }

    private fun readDnsName(data: ByteArray, length: Int, startOffset: Int): Pair<String, Int>? {
        val labels = mutableListOf<String>()
        var offset = startOffset
        var jumped = false
        var endOffset = startOffset
        var guard = 0

        while (offset < length && guard++ < 64) {
            val len = data[offset].toInt() and 0xFF
            if (len == 0) {
                if (!jumped) endOffset = offset + 1
                break
            }
            if ((len and 0xC0) == 0xC0) {
                if (offset + 1 >= length) return null
                val ptr = ((len and 0x3F) shl 8) or (data[offset + 1].toInt() and 0xFF)
                if (!jumped) {
                    endOffset = offset + 2
                    jumped = true
                }
                offset = ptr
            } else {
                offset++
                if (offset + len > length) return null
                labels += String(data, offset, len, Charsets.UTF_8)
                offset += len
                if (!jumped) endOffset = offset
            }
        }
        return labels.joinToString(".") to endOffset
    }

    companion object {
        private const val TAG = "MdnsResponder"
    }
}
