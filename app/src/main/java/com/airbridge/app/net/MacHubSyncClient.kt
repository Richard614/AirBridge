package com.airbridge.app.net

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import com.airbridge.app.data.ContactRepository
import com.airbridge.app.model.NearbyPeer
import com.airbridge.app.model.NearbyPeerKind
import com.airbridge.app.model.TransferDirection
import com.airbridge.app.model.TransferItem
import com.airbridge.app.model.TransferKind
import com.airbridge.app.model.TransferStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Collections

/**
 * Outbound reverse-pull client from Android -> Mac Hub.
 * Because Android VPNs often block INBOUND connections to the phone while allowing OUTBOUND
 * connections to the Mac on LAN, this client initiates an outbound SSE stream to the discovered
 * Mac AirBridge app and automatically pulls files/texts sent by Mac (or shared by iPhone)
 * straight into Android Gallery/Downloads — working seamlessly even with VPN turned ON!
 */
class MacHubSyncClient(
    private val context: Context,
    private val repository: ContactRepository,
    private val scope: CoroutineScope,
    private val onIncomingSaved: (TransferItem) -> Unit
) {
    private val prefs = context.getSharedPreferences("airbridge_mac_sync", Context.MODE_PRIVATE)
    private val seenItemIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private var monitorJob: Job? = null
    private var sseJob: Job? = null
    @Volatile
    private var currentMacEndpoint: String? = null

    fun start() {
        stop()
        monitorJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val lanMac = repository.nearbyPeers.value.firstOrNull {
                    it.kind == NearbyPeerKind.MAC_AGENT && it.ip.isNotBlank() && it.port > 0 && !LanDiscoveryManager.isTailscaleIp(it.ip)
                }
                val anyMac = lanMac ?: repository.nearbyPeers.value.firstOrNull {
                    it.kind == NearbyPeerKind.MAC_AGENT && it.ip.isNotBlank() && it.port > 0
                } ?: run {
                    val s = repository.settings.value
                    val rHost = s.remoteHost.trim()
                    if (rHost.isNotBlank()) {
                        NearbyPeer(
                            id = "pc_$rHost",
                            name = s.remoteName.ifBlank { "远程电脑 ($rHost)" },
                            deviceModel = "5G 远程直连 · 灵犀电脑端",
                            ip = rHost,
                            port = s.remotePort,
                            kind = NearbyPeerKind.MAC_AGENT
                        )
                    } else null
                }
                if (anyMac != null) {
                    val endpoint = "${anyMac.ip}:${anyMac.port}"
                    if (endpoint != currentMacEndpoint || sseJob?.isActive != true) {
                        currentMacEndpoint = endpoint
                        startSseLoop(anyMac)
                    }
                }
                delay(4_000L)
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
        sseJob?.cancel()
        sseJob = null
        currentMacEndpoint = null
    }

    private fun startSseLoop(macPeer: NearbyPeer) {
        sseJob?.cancel()
        sseJob = scope.launch(Dispatchers.IO) {
            val baseUrl = "http://${macPeer.ip}:${macPeer.port}"
            while (isActive) {
                try {
                    val (token, myContactId) = checkInWithMac(baseUrl) ?: run {
                        delay(5_000L)
                        return@run null
                    } ?: continue

                    // Connect outbound SSE stream to Mac
                    val encTok = URLEncoder.encode(token, "UTF-8")
                    val conn = (URL("$baseUrl/api/events?token=$encTok").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 8_000
                        readTimeout = 0 // persistent SSE
                        setRequestProperty("Accept", "text/event-stream")
                    }
                    try {
                        if (conn.responseCode !in 200..299) {
                            delay(5_000L)
                            continue
                        }
                        Log.i(TAG, "Outbound SSE connected to Mac Hub at $baseUrl")
                        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                            while (isActive) {
                                val line = reader.readLine() ?: break
                                if (line.startsWith("data:")) {
                                    val jsonStr = line.removePrefix("data:").trim()
                                    handleSsePayload(baseUrl, macPeer.name, token, myContactId, jsonStr)
                                }
                            }
                        }
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "Mac SSE reconnecting: ${e.message}")
                }
                delay(4_000L)
            }
        }
    }

    private fun checkInWithMac(baseUrl: String): Pair<String, String>? {
        val savedTok = prefs.getString("tok_$baseUrl", null)
        val settings = repository.settings.value
        val payload = JSONObject()
            .put("deviceName", settings.deviceName)
            .put("deviceModel", "Android · 灵犀隔空")
            .toString()
            .toByteArray(Charsets.UTF_8)

        val conn = (URL("$baseUrl/api/guest/hello").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 6_000
            readTimeout = 10_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (!savedTok.isNullOrBlank()) {
                setRequestProperty("X-Contact-Token", savedTok)
            }
        }
        return try {
            conn.outputStream.use { it.write(payload) }
            if (conn.responseCode !in 200..299) return null
            val respStr = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(respStr)
            val tok = json.optString("token")
            val cid = json.optString("contactId")
            if (tok.isBlank() || cid.isBlank()) return null
            prefs.edit().putString("tok_$baseUrl", tok).apply()
            tok to cid
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun handleSsePayload(
        baseUrl: String,
        macName: String,
        token: String,
        myContactId: String,
        jsonStr: String
    ) {
        val msg = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return
        if (msg.optString("type") != "new_item") return
        val itemJson = msg.optJSONObject("item") ?: return

        val itemId = itemJson.optString("id")
        if (itemId.isBlank() || !seenItemIds.add(itemId)) return

        val direction = itemJson.optString("direction")
        val sourceContactId = itemJson.optString("contactId")
        val sourceContactName = itemJson.optString("contactName", macName)
        val myIp = NetworkUtils.getPrimaryIpv4()
        // Never re-download files/texts that THIS Android phone itself just sent to Mac!
        if (direction == "INCOMING" && (sourceContactId == myContactId || (!myIp.isNullOrBlank() && sourceContactId == "android_$myIp"))) {
            return
        }

        val senderLabel = if (direction == "OUTGOING") macName else sourceContactName
        val kind = itemJson.optString("kind")

        if (kind == "TEXT") {
            val text = itemJson.optString("textContent", "").trim()
            if (text.isEmpty()) return
            if (repository.settings.value.autoCopyIncomingText) {
                runCatching {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("AirBridge", text))
                }
            }
            val saved = TransferItem(
                id = itemId,
                direction = TransferDirection.INCOMING,
                kind = TransferKind.TEXT,
                contactId = "mac_hub",
                contactName = senderLabel,
                peerModel = "macOS · 灵犀隔空",
                peerKind = NearbyPeerKind.MAC_AGENT,
                isFromTrustedContact = true,
                fileName = "文本消息",
                mimeType = "text/plain",
                sizeBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
                textContent = text,
                status = TransferStatus.COMPLETED
            )
            repository.addTransfer(saved)
            onIncomingSaved(saved)
            ackOnMac(baseUrl, itemId, token)
        } else if (kind == "FILE") {
            val fileName = itemJson.optString("fileName", "mac_file_${System.currentTimeMillis()}")
            val mimeType = itemJson.optString("mimeType", ContactRepository.guessMimeFromName(fileName))
            scope.launch(Dispatchers.IO) {
                downloadFileFromMac(baseUrl, itemId, fileName, mimeType, senderLabel, token)
            }
        }
    }

    private fun downloadFileFromMac(
        baseUrl: String,
        itemId: String,
        fileName: String,
        mimeType: String,
        senderLabel: String,
        token: String
    ) {
        val encTok = URLEncoder.encode(token, "UTF-8")
        val url = URL("$baseUrl/api/download/${URLEncoder.encode(itemId, "UTF-8")}?token=$encTok")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 300_000
        }
        try {
            if (conn.responseCode !in 200..299) return
            val saveToGallery = repository.settings.value.autoSavePhotosToGallery
            val handle = MediaSaver.openDestination(context, fileName, mimeType, saveToGallery)
            var bytesWritten = 0L
            var success = false
            try {
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        handle.outputStream.write(buf, 0, r)
                        bytesWritten += r
                    }
                    handle.outputStream.flush()
                }
                success = bytesWritten > 0L
            } finally {
                handle.finalizeBlock(success)
            }
            if (success) {
                val item = TransferItem(
                    id = itemId,
                    direction = TransferDirection.INCOMING,
                    kind = TransferKind.FILE,
                    contactId = "mac_hub",
                    contactName = senderLabel,
                    peerModel = "macOS · 灵犀隔空",
                    peerKind = NearbyPeerKind.MAC_AGENT,
                    isFromTrustedContact = true,
                    fileName = handle.displayName,
                    mimeType = mimeType,
                    sizeBytes = bytesWritten,
                    localPath = handle.filePath,
                    contentUri = handle.contentUri?.toString(),
                    status = TransferStatus.COMPLETED
                )
                repository.addTransfer(item)
                onIncomingSaved(item)
                ackOnMac(baseUrl, itemId, token)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Pull from Mac failed: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    private fun ackOnMac(baseUrl: String, itemId: String, token: String) {
        runCatching {
            val conn = (URL("$baseUrl/api/items/${URLEncoder.encode(itemId, "UTF-8")}/ack").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("X-Contact-Token", token)
            }
            conn.responseCode
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "MacHubSyncClient"
    }
}
