package com.airbridge.app.net

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.OpenableColumns
import android.util.Log
import com.airbridge.app.data.ContactRepository
import com.airbridge.app.model.NearbyPeer
import com.airbridge.app.model.NearbyPeerKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLEncoder

/**
 * Discovers nearby devices on the current Wi-Fi / Hotspot LAN automatically without QR scanning:
 * 1. UDP broadcast listener (port 45876) for macOS/desktop AirBridge agents (`airbridge_mac.py`)
 * 2. Android NsdManager Bonjour browser for `_airbridge._tcp.`, `_companion-link._tcp.`, `_airplay._tcp.`, `_smb._tcp.`
 *    so nearby Macs and iPhones show up immediately in the Android radar!
 * Also provides direct HTTP push to macOS AirBridge agents (zero browser needed on Mac!).
 */
class LanDiscoveryManager(
    private val context: Context,
    private val repository: ContactRepository,
    private val scope: CoroutineScope
) {
    private var udpSocket: DatagramSocket? = null
    private var udpListenJob: Job? = null
    private var udpProbeJob: Job? = null
    private var subnetScanJob: Job? = null
    private var pruneJob: Job? = null
    private var nsdManager: NsdManager? = null
    private val activeListeners = mutableListOf<NsdManager.DiscoveryListener>()

    fun start() {
        stop()
        repository.updateRuntimeState { it.copy(isScanningLan = true) }
        startUdpDiscovery()
        startNsdBrowsers()
        triggerSubnetScan()
        pruneJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(10_000L)
                repository.pruneStaleNearbyPeers(maxAgeMs = 45_000L)
            }
        }
    }

    fun stop() {
        udpListenJob?.cancel()
        udpListenJob = null
        udpProbeJob?.cancel()
        udpProbeJob = null
        subnetScanJob?.cancel()
        subnetScanJob = null
        pruneJob?.cancel()
        pruneJob = null
        runCatching { udpSocket?.close() }
        udpSocket = null
        stopNsdBrowsers()
        repository.updateRuntimeState { it.copy(isScanningLan = false) }
    }

    fun triggerScanNow() {
        scope.launch(Dispatchers.IO) {
            sendUdpDiscoveryProbe()
        }
        triggerSubnetScan()
        stopNsdBrowsers()
        startNsdBrowsers()
    }

    /**
     * Automatically sweeps the current /24 LAN subnet on TCP port 8766 (plus saved contacts' last IPs)
     * in ~1 second so Android discovers Windows/Mac PCs automatically with ZERO manual IP typing,
     * even when a router or firewall blocks UDP broadcasts!
     */
    private fun triggerSubnetScan() {
        subnetScanJob?.cancel()
        subnetScanJob = scope.launch(Dispatchers.IO) {
            val myIps = NetworkUtils.getLocalIpv4Addresses()
            val gate = Semaphore(64)

            // 0. Probe configured 5G Remote PC (e.g. Tailscale 100.x.x.x) first — works even on pure 5G cellular!
            val settings = repository.settings.value
            val configuredRemoteHost = settings.remoteHost.trim()
            if (configuredRemoteHost.isNotBlank() && configuredRemoteHost !in myIps) {
                val remotePeer = probePcHost(configuredRemoteHost, settings.remotePort, timeoutMs = 1_800)
                if (remotePeer != null) {
                    if (remotePeer.name.isNotBlank() && remotePeer.name != settings.remoteName) {
                        repository.updateSettings { it.copy(remoteName = remotePeer.name) }
                    }
                    val existing = repository.findContactByPeerIdOrIp(remotePeer.id, configuredRemoteHost)
                    repository.upsertNearbyPeer(
                        if (existing != null) {
                            remotePeer.copy(
                                id = existing.id,
                                name = existing.name,
                                token = existing.token,
                                isTrustedContact = true,
                                contactId = existing.id
                            )
                        } else remotePeer
                    )
                }
            }

            // 1. Immediately probe saved contacts' last known IPs (covers cross-subnet & Tailscale contacts too!)
            val savedJobs = repository.contacts.value
                .filter { !it.lastIp.isNullOrBlank() && it.lastIp !in myIps }
                .map { contact ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val timeout = if (isTailscaleIp(contact.lastIp)) 1_500 else 500
                            val peer = probePcHost(contact.lastIp!!, contact.peerPort ?: 8766, timeoutMs = timeout)
                            if (peer != null) {
                                repository.upsertNearbyPeer(
                                    peer.copy(
                                        id = contact.id,
                                        name = contact.name,
                                        token = contact.token,
                                        isTrustedContact = true,
                                        contactId = contact.id
                                    )
                                )
                            }
                        }
                    }
                }
            savedJobs.awaitAll()

            // 2. Parallel fast TCP probe across true local LAN /24 subnet on port 8766 (skip 100.64/10 Tailscale CGNAT!)
            val primaryIp = myIps.firstOrNull { !isTailscaleIp(it) } ?: return@launch
            val parts = primaryIp.split('.')
            if (parts.size != 4) return@launch
            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"

            val jobs = (1..254).mapNotNull { hostOctet ->
                val ip = "$prefix.$hostOctet"
                if (ip in myIps) return@mapNotNull null
                async(Dispatchers.IO) {
                    gate.withPermit {
                        if (!isActive) return@withPermit
                        val sock = java.net.Socket()
                        val open = try {
                            sock.connect(InetSocketAddress(ip, 8766), 350)
                            true
                        } catch (_: Exception) {
                            false
                        } finally {
                            runCatching { sock.close() }
                        }
                        if (open) {
                            val peer = probePcHost(ip, 8766, timeoutMs = 1500)
                            if (peer != null) {
                                val existing = repository.findContactByPeerIdOrIp(peer.id, ip)
                                repository.upsertNearbyPeer(
                                    if (existing != null) {
                                        peer.copy(
                                            id = existing.id,
                                            name = existing.name,
                                            token = existing.token,
                                            isTrustedContact = true,
                                            contactId = existing.id
                                        )
                                    } else peer
                                )
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }
    }

    private fun startUdpDiscovery() {
        udpListenJob = scope.launch(Dispatchers.IO) {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                }
                WifiNetworkBinder.bindDatagramToWifi(sock)
                udpSocket = sock

                udpProbeJob = scope.launch(Dispatchers.IO) {
                    while (isActive) {
                        sendUdpDiscoveryProbe()
                        delay(6_000L)
                    }
                }

                val buf = ByteArray(2048)
                while (isActive && !sock.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                    handleUdpPacket(msg, pkt.address.hostAddress ?: continue)
                }
            } catch (e: Exception) {
                Log.w(TAG, "UDP discovery ended: ${e.message}")
            }
        }
    }

    private fun sendUdpDiscoveryProbe() {
        val sock = udpSocket ?: return
        if (sock.isClosed) return
        val settings = repository.settings.value
        val ip = NetworkUtils.getPrimaryIpv4() ?: return
        val probe = JSONObject()
            .put("type", "airbridge_hello")
            .put("role", "android")
            .put("name", settings.deviceName)
            .put("ip", ip)
            .put("port", settings.port)
            .toString()
            .toByteArray(Charsets.UTF_8)

        runCatching {
            val bcast = InetAddress.getByName("255.255.255.255")
            sock.send(DatagramPacket(probe, probe.size, bcast, UDP_DISCOVERY_PORT))
        }
        // Also send to /24 directed broadcast (works better on hotspots & some routers)
        val parts = ip.split('.')
        if (parts.size == 4) {
            runCatching {
                val subnetBcast = InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255")
                sock.send(DatagramPacket(probe, probe.size, subnetBcast, UDP_DISCOVERY_PORT))
            }
        }
    }

    private fun handleUdpPacket(raw: String, senderIp: String) {
        val myIps = NetworkUtils.getLocalIpv4Addresses()
        if (senderIp in myIps) return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (json.optString("type") != "airbridge_agent") return

        val peerId = json.optString("id").ifBlank { "mac_$senderIp" }
        val name = json.optString("name", "我的 Mac")
        val model = json.optString("model", "macOS · 灵犀接收端")
        val port = json.optInt("port", 8766)
        val existingContact = repository.findContactByPeerIdOrIp(peerId, senderIp)

        repository.upsertNearbyPeer(
            NearbyPeer(
                id = peerId,
                name = existingContact?.name ?: name,
                deviceModel = model,
                ip = senderIp,
                port = port,
                kind = NearbyPeerKind.MAC_AGENT,
                token = existingContact?.token ?: peerId,
                isTrustedContact = existingContact != null,
                contactId = existingContact?.id
            )
        )
    }

    private fun startNsdBrowsers() {
        val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsdManager = mgr
        val serviceTypes = listOf(
            "_airbridge._tcp.",
            "_companion-link._tcp.",
            "_airplay._tcp.",
            "_smb._tcp."
        )
        serviceTypes.forEach { st ->
            runCatching {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                    override fun onDiscoveryStarted(serviceType: String) = Unit
                    override fun onDiscoveryStopped(serviceType: String) = Unit
                    override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        resolveService(mgr, serviceInfo, st)
                    }
                }
                activeListeners += listener
                mgr.discoverServices(st, NsdManager.PROTOCOL_DNS_SD, listener)
            }
        }
    }

    private fun stopNsdBrowsers() {
        val mgr = nsdManager ?: return
        activeListeners.forEach { listener ->
            runCatching { mgr.stopServiceDiscovery(listener) }
        }
        activeListeners.clear()
    }

    @Suppress("DEPRECATION")
    private fun resolveService(mgr: NsdManager, info: NsdServiceInfo, serviceType: String) {
        runCatching {
            mgr.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val host = resolved.host?.hostAddress ?: return
                    val myIps = NetworkUtils.getLocalIpv4Addresses()
                    if (host in myIps || host.contains(":")) return

                    val rawName = resolved.serviceName.trim()
                    if (rawName.startsWith("AirBridge-", ignoreCase = true)) return

                    val kind = if (serviceType == "_airbridge._tcp.") {
                        NearbyPeerKind.MAC_AGENT
                    } else {
                        NearbyPeerKind.APPLE_MDNS
                    }

                    val guessedModel = when {
                        serviceType == "_airbridge._tcp." -> "macOS · 灵犀接收端"
                        serviceType == "_smb._tcp." || rawName.contains("Mac", ignoreCase = true) -> "macOS · 局域网已发现"
                        rawName.contains("iPad", ignoreCase = true) -> "iPad · 局域网已发现"
                        else -> "iPhone / Apple · 局域网已发现"
                    }

                    val existingContact = repository.findContactByPeerIdOrIp(rawName, host)
                    val peerId = if (kind == NearbyPeerKind.MAC_AGENT) "mac_$host" else "apple_$host"

                    repository.upsertNearbyPeer(
                        NearbyPeer(
                            id = peerId,
                            name = existingContact?.name ?: rawName,
                            deviceModel = guessedModel,
                            ip = host,
                            port = resolved.port,
                            kind = kind,
                            token = existingContact?.token,
                            isTrustedContact = existingContact != null,
                            contactId = existingContact?.id
                        )
                    )
                }
            })
        }
    }

    companion object {
        private const val TAG = "LanDiscoveryManager"
        const val UDP_DISCOVERY_PORT = 45876

        fun isTailscaleIp(ip: String?): Boolean {
            if (ip.isNullOrBlank()) return false
            val parts = ip.trim().split('.')
            if (parts.size != 4) return false
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            return a == 100 && b in 64..127
        }

        /**
         * Directly pushes a local Android Uri straight to a discovered macOS/Windows AirBridge agent over LAN or 5G Tailscale HTTP.
         */
        fun probePcHost(ip: String, port: Int = 8766, timeoutMs: Int = 5_000): NearbyPeer? {
            return try {
                val url = URL("http://$ip:$port/ping")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                }
                try {
                    if (conn.responseCode !in 200..299) return null
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val json = JSONObject(body)
                    if (!json.optBoolean("ok", false)) return null
                    val name = json.optString("deviceName", "电脑 ($ip)")
                    val modelLabel = if (isTailscaleIp(ip)) "5G 远程直连 · 灵犀电脑端" else "电脑 · 灵犀接收端"
                    NearbyPeer(
                        id = "pc_$ip",
                        name = name,
                        deviceModel = modelLabel,
                        ip = ip,
                        port = port,
                        kind = NearbyPeerKind.MAC_AGENT,
                        token = "pc_$ip",
                        isTrustedContact = false
                    )
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                null
            }
        }

        fun pushUriToMacAgent(
            context: Context,
            peer: NearbyPeer,
            uri: Uri,
            senderName: String
        ): Pair<Boolean, String> {
            val resolver = context.contentResolver
            var displayName = "android_${System.currentTimeMillis()}"
            var size = -1L
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0 && !c.isNull(nIdx)) displayName = c.getString(nIdx)
                    if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                }
            }
            val mimeType = resolver.getType(uri) ?: ContactRepository.guessMimeFromName(displayName)
            val url = URL("http://${peer.ip}:${peer.port}/receive/file")
            val conn = WifiNetworkBinder.openLanConnection(url).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 12_000
                readTimeout = 300_000
                setRequestProperty("Content-Type", mimeType)
                setRequestProperty("X-File-Name", URLEncoder.encode(displayName, "UTF-8"))
                setRequestProperty("X-Sender-Name", URLEncoder.encode(senderName, "UTF-8"))
                if (size > 0L) {
                    setFixedLengthStreamingMode(size)
                } else {
                    setChunkedStreamingMode(64 * 1024)
                }
            }
            return try {
                resolver.openInputStream(uri)?.use { input ->
                    conn.outputStream.use { out: OutputStream ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                        out.flush()
                    }
                } ?: return false to "无法读取文件"
                val code = conn.responseCode
                if (code in 200..299) {
                    true to displayName
                } else {
                    false to "Mac 端返回状态码 $code"
                }
            } catch (e: Exception) {
                false to (e.message ?: "连接 Mac 失败")
            } finally {
                conn.disconnect()
            }
        }

        fun pushTextToMacAgent(
            peer: NearbyPeer,
            text: String,
            senderName: String
        ): Boolean {
            val url = URL("http://${peer.ip}:${peer.port}/receive/text")
            val payload = JSONObject()
                .put("text", text)
                .put("senderName", senderName)
                .toString()
                .toByteArray(Charsets.UTF_8)
            val conn = WifiNetworkBinder.openLanConnection(url).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(payload.size)
            }
            return try {
                conn.outputStream.use { it.write(payload) }
                conn.responseCode in 200..299
            } catch (_: Exception) {
                false
            } finally {
                conn.disconnect()
            }
        }
    }
}
