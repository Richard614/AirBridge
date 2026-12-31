package com.airbridge.app.net

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.util.Log
import com.airbridge.app.data.ContactRepository
import com.airbridge.app.model.IncomingApprovalRequest
import com.airbridge.app.model.PostTransferContactPrompt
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
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

/**
 * Pure Kotlin streaming HTTP/1.1 + SSE server optimized for Android <-> iPhone/macOS LAN transfers.
 * Supports:
 * - Zero-QR instant guest check-in (/api/guest/hello) so devices appear in Android Nearby Radar immediately
 * - Post-transfer "Add as Trusted Contact" promotion without reconnecting
 * - Direct streaming uploads/downloads for multi-GB 4K videos with zero RAM bloat
 */
class HttpBridgeServer(
    private val context: Context,
    private val repository: ContactRepository,
    private val scope: CoroutineScope,
    private val onIncomingTransferSaved: (TransferItem) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val cachedIndexHtml: ByteArray by lazy {
        context.assets.open("web/index.html").use { it.readBytes() }
    }

    private val cachedTouchIconPng: ByteArray by lazy {
        renderTouchIconPng()
    }

    fun start(port: Int) {
        stop()
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
                serverSocket = ss
                Log.i(TAG, "HTTP server listening on port $port")

                while (isActive && !ss.isClosed) {
                    val client = ss.accept()
                    scope.launch(Dispatchers.IO) {
                        handleClient(client)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "HTTP server loop ended: ${e.message}")
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private suspend fun handleClient(socket: Socket) {
        try {
            WifiNetworkBinder.bindSocketToWifi(socket)
            socket.tcpNoDelay = true
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val output = socket.getOutputStream()

            val request = parseHttpRequestHeader(input) ?: return
            routeRequest(socket, request, input, output)
        } catch (e: Exception) {
            Log.d(TAG, "Client connection ended: ${e.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>
    ) {
        val contentLength: Long get() = headers["content-length"]?.toLongOrNull() ?: -1L
        val isChunked: Boolean get() = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentType: String get() = headers["content-type"] ?: "application/octet-stream"

        fun extractToken(): String? {
            headers["x-contact-token"]?.takeIf { it.isNotBlank() }?.let { return it.trim() }
            query["token"]?.takeIf { it.isNotBlank() }?.let { return it.trim() }
            headers["authorization"]?.let { auth ->
                if (auth.startsWith("Bearer ", ignoreCase = true)) {
                    return auth.substring(7).trim()
                }
            }
            headers["cookie"]?.split(';')?.forEach { part ->
                val kv = part.trim().split('=', limit = 2)
                if (kv.size == 2 && kv[0] == "ab_token" && kv[1].isNotBlank()) {
                    return runCatching { URLDecoder.decode(kv[1], "UTF-8") }.getOrDefault(kv[1])
                }
            }
            return null
        }

        fun isSameOriginOrNonBrowser(): Boolean {
            val originRaw = headers["origin"]?.trim() ?: return true
            if (originRaw.isEmpty()) return true
            val hostRaw = headers["host"]?.trim()?.lowercase(Locale.US) ?: return false
            if (hostRaw.isEmpty()) return false
            val lowOrigin = originRaw.lowercase(Locale.US)
            val isHttps = lowOrigin.startsWith("https://")
            val originHost = lowOrigin
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore('/')
            fun stripDefault(a: String): String = when {
                isHttps && a.endsWith(":443") -> a.dropLast(4)
                !isHttps && a.endsWith(":80") -> a.dropLast(3)
                else -> a
            }
            return stripDefault(originHost) == stripDefault(hostRaw)
        }
    }

    private suspend fun routeRequest(
        socket: Socket,
        req: HttpRequest,
        input: BufferedInputStream,
        output: OutputStream
    ) {
        if (req.method == "OPTIONS") {
            writeResponse(output, 403, "Forbidden", "text/plain", ByteArray(0))
            return
        }

        if (req.method == "POST" && !req.isSameOriginOrNonBrowser()) {
            writeError(output, 403, "已拦截跨站请求")
            return
        }

        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        val path = req.path
        when {
            req.method == "GET" && (path == "/" || path == "/pair" || path == "/index.html") -> {
                writeResponse(output, 200, "OK", "text/html; charset=utf-8", cachedIndexHtml)
            }

            req.method == "GET" && path == "/manifest.webmanifest" -> {
                val s = repository.settings.value
                val manifest = JSONObject()
                    .put("name", "灵犀隔空 · ${s.deviceName}")
                    .put("short_name", "灵犀隔空")
                    .put("start_url", "/")
                    .put("display", "standalone")
                    .put("background_color", "#0B1120")
                    .put("theme_color", "#0A84FF")
                    .put(
                        "icons",
                        JSONArray().put(
                            JSONObject()
                                .put("src", "/apple-touch-icon.png")
                                .put("sizes", "180x180")
                                .put("type", "image/png")
                        )
                    )
                writeJson(output, 200, manifest)
            }

            req.method == "GET" && path == "/apple-touch-icon.png" -> {
                writeResponse(output, 200, "OK", "image/png", cachedTouchIconPng)
            }

            req.method == "GET" && path == "/api/ping" -> {
                val s = repository.settings.value
                val rt = repository.runtimeState.value
                writeJson(
                    output,
                    200,
                    JSONObject()
                        .put("ok", true)
                        .put("deviceName", s.deviceName)
                        .put("mdnsUrl", rt.mdnsUrl)
                        .put("ipUrl", rt.ipUrl ?: JSONObject.NULL)
                )
            }

            // Zero-QR instant check-in so iPhone/Mac appears immediately in Android's Nearby Devices!
            req.method == "POST" && path == "/api/guest/hello" -> {
                val bodyStr = readBodyString(input, req, maxBytes = 64 * 1024)
                val body = runCatching { JSONObject(bodyStr) }.getOrNull() ?: JSONObject()
                val deviceName = body.optString("deviceName", "附近设备")
                val deviceModel = body.optString("deviceModel", "Apple · Browser")
                val identity = repository.registerOrRefreshGuest(
                    existingToken = req.extractToken(),
                    deviceName = deviceName,
                    deviceModel = deviceModel,
                    remoteIp = remoteIp
                )
                val s = repository.settings.value
                val rt = repository.runtimeState.value
                val resp = JSONObject()
                    .put("ok", true)
                    .put("token", identity.token)
                    .put("contactId", identity.id)
                    .put("contactName", identity.name)
                    .put("isTrusted", identity.isTrusted)
                    .put("autoAccept", identity.autoAccept)
                    .put("androidName", s.deviceName)
                    .put("mdnsUrl", rt.mdnsUrl)
                    .put("ipUrl", rt.ipUrl ?: JSONObject.NULL)
                    .put(
                        "shortcutUploadUrl",
                        "${rt.bestReachableUrl}/api/quick-upload?token=${encodeUrl(identity.token)}"
                    )
                val extraHeaders = mapOf(
                    "Set-Cookie" to "ab_token=${encodeUrl(identity.token)}; Path=/; Max-Age=315360000; SameSite=Lax"
                )
                writeResponse(
                    output,
                    200,
                    "OK",
                    "application/json; charset=utf-8",
                    resp.toString().toByteArray(Charsets.UTF_8),
                    extraHeaders
                )
            }

            // Optional 6-digit pairing code endpoint (still supported for explicit pre-pairing)
            req.method == "POST" && path == "/api/pair/complete" -> {
                val bodyStr = readBodyString(input, req, maxBytes = 64 * 1024)
                val body = runCatching { JSONObject(bodyStr) }.getOrNull()
                if (body == null) {
                    writeError(output, 400, "请求格式错误")
                    return
                }
                val code = body.optString("code", "").trim()
                val deviceName = body.optString("deviceName", "我的设备")
                val deviceModel = body.optString("deviceModel", "Apple · Browser")

                val contact = repository.completePairing(code, deviceName, deviceModel, remoteIp)
                if (contact == null) {
                    writeError(output, 403, "配对码无效或已过期")
                    return
                }
                val s = repository.settings.value
                val rt = repository.runtimeState.value
                val resp = JSONObject()
                    .put("ok", true)
                    .put("token", contact.token)
                    .put("contactId", contact.id)
                    .put("contactName", contact.name)
                    .put("isTrusted", true)
                    .put("autoAccept", contact.autoAccept)
                    .put("androidName", s.deviceName)
                    .put("mdnsUrl", rt.mdnsUrl)
                    .put("ipUrl", rt.ipUrl ?: JSONObject.NULL)
                    .put(
                        "shortcutUploadUrl",
                        "${rt.bestReachableUrl}/api/quick-upload?token=${encodeUrl(contact.token)}"
                    )

                val extraHeaders = mapOf(
                    "Set-Cookie" to "ab_token=${encodeUrl(contact.token)}; Path=/; Max-Age=315360000; SameSite=Lax"
                )
                writeResponse(
                    output,
                    200,
                    "OK",
                    "application/json; charset=utf-8",
                    resp.toString().toByteArray(Charsets.UTF_8),
                    extraHeaders
                )
            }

            req.method == "GET" && path == "/api/status" -> {
                val identity = requirePeerIdentity(req, output) ?: return
                if (identity.isTrusted) repository.touchContact(identity.id)
                val s = repository.settings.value
                val rt = repository.runtimeState.value
                val items = repository.transfers.value.filter { it.contactId == identity.id }.take(50)
                val itemsArr = JSONArray()
                items.forEach { itemsArr.put(repository.transferToJson(it)) }

                val resp = JSONObject()
                    .put("ok", true)
                    .put("androidName", s.deviceName)
                    .put("mdnsUrl", rt.mdnsUrl)
                    .put("ipUrl", rt.ipUrl ?: JSONObject.NULL)
                    .put(
                        "contact",
                        JSONObject()
                            .put("id", identity.id)
                            .put("name", identity.name)
                            .put("isTrusted", identity.isTrusted)
                            .put("autoAccept", identity.autoAccept)
                            .put(
                                "shortcutUploadUrl",
                                "${rt.bestReachableUrl}/api/quick-upload?token=${encodeUrl(identity.token)}"
                            )
                    )
                    .put("items", itemsArr)
                writeJson(output, 200, resp)
            }

            req.method == "GET" && path == "/api/events" -> {
                val identity = requirePeerIdentity(req, output) ?: return
                handleSseStream(socket, identity, output)
            }

            req.method == "POST" && (path == "/api/upload" || path == "/api/quick-upload") -> {
                val identity = requirePeerIdentity(req, output) ?: return
                handleUpload(req, identity, remoteIp, input, output)
            }

            req.method == "POST" && path == "/api/text" -> {
                val identity = requirePeerIdentity(req, output) ?: return
                handleIncomingText(req, identity, remoteIp, input, output)
            }

            req.method == "GET" && path.startsWith("/api/download/") -> {
                val identity = requirePeerIdentity(req, output) ?: return
                val itemId = path.removePrefix("/api/download/").substringBefore('/')
                handleDownload(req, identity, itemId, output)
            }

            req.method == "POST" && path.startsWith("/api/items/") && path.endsWith("/ack") -> {
                val identity = requirePeerIdentity(req, output) ?: return
                val itemId = path.removePrefix("/api/items/").removeSuffix("/ack")
                repository.markItemDownloaded(itemId, identity.id)
                if (!identity.isTrusted) {
                    repository.offerAddContactAfterTransfer(
                        PostTransferContactPrompt(
                            peerId = identity.id,
                            peerName = identity.name,
                            deviceModel = identity.deviceModel,
                            token = identity.token,
                            ip = identity.ip ?: remoteIp,
                            port = identity.port,
                            peerKind = identity.kind
                        )
                    )
                }
                writeJson(output, 200, JSONObject().put("ok", true))
            }

            else -> {
                writeError(output, 404, "Not Found")
            }
        }
    }

    private fun requirePeerIdentity(req: HttpRequest, output: OutputStream): ContactRepository.ActivePeerIdentity? {
        val token = req.extractToken()
        val identity = repository.resolveIdentityByToken(token)
        if (identity == null) {
            writeError(output, 401, "会话已失效，请刷新页面重新连入局域网")
            return null
        }
        return identity
    }

    private suspend fun handleSseStream(
        socket: Socket,
        identity: ContactRepository.ActivePeerIdentity,
        output: OutputStream
    ) {
        socket.soTimeout = 0
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/event-stream; charset=utf-8\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Connection: keep-alive\r\n")
            append("X-Content-Type-Options: nosniff\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        val hello = JSONObject()
            .put("type", "connected")
            .put("contactId", identity.id)
            .put("isTrusted", identity.isTrusted)
            .put("androidName", repository.settings.value.deviceName)
            .toString()
        output.write("data: $hello\n\n".toByteArray(Charsets.UTF_8))
        output.flush()

        repository.markContactOnline(identity.id, true)

        val heartbeatJob = scope.launch(Dispatchers.IO) {
            while (isActive && !socket.isClosed) {
                delay(15_000L)
                try {
                    synchronized(output) {
                        output.write(": ping\n\n".toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                } catch (_: Exception) {
                    runCatching { socket.close() }
                    break
                }
            }
        }

        try {
            repository.sseEvents.collect { (targetId, payload) ->
                if (targetId == "*" || targetId == identity.id) {
                    synchronized(output) {
                        output.write("data: $payload\n\n".toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                }
            }
        } catch (_: Exception) {
            // Client disconnected
        } finally {
            heartbeatJob.cancel()
            repository.markContactOnline(identity.id, false)
        }
    }

    private suspend fun handleUpload(
        req: HttpRequest,
        identity: ContactRepository.ActivePeerIdentity,
        remoteIp: String,
        input: BufferedInputStream,
        output: OutputStream
    ) {
        if (identity.isTrusted) repository.touchContact(identity.id)

        val rawName = req.headers["x-file-name"]?.let { decodeUrl(it) }
            ?: req.query["name"]?.takeIf { it.isNotBlank() }
            ?: parseFilenameFromDisposition(req.headers["content-disposition"])
            ?: defaultFileNameForMime(req.contentType)

        val rawMime = req.headers["x-mime-type"]?.takeIf { it.isNotBlank() }
            ?: req.contentType.substringBefore(';').trim().takeIf {
                it.isNotBlank() && !it.startsWith("multipart/", ignoreCase = true)
            }
            ?: ContactRepository.guessMimeFromName(rawName)

        if (!identity.autoAccept) {
            val reqId = UUID.randomUUID().toString()
            val approved = withTimeoutOrNull(60_000L) {
                repository.requestIncomingApproval(
                    IncomingApprovalRequest(
                        id = reqId,
                        contactName = identity.name,
                        fileName = rawName,
                        sizeBytes = req.contentLength.coerceAtLeast(0L),
                        kind = TransferKind.FILE
                    )
                )
            } ?: false
            if (!approved) {
                writeError(output, 403, "安卓端已拒绝接收该文件")
                return
            }
        }

        val saveToGallery = repository.settings.value.autoSavePhotosToGallery
        val savedItem = if (req.contentType.startsWith("multipart/form-data", ignoreCase = true)) {
            receiveMultipartUpload(req, identity, remoteIp, input, saveToGallery)
        } else {
            receiveRawUpload(req, identity, remoteIp, input, rawName, rawMime, saveToGallery)
        }

        if (savedItem == null) {
            writeError(output, 400, "文件上传失败或内容为空")
            return
        }

        repository.addTransfer(savedItem)
        onIncomingTransferSaved(savedItem)

        if (!identity.isTrusted) {
            repository.offerAddContactAfterTransfer(
                PostTransferContactPrompt(
                    peerId = identity.id,
                    peerName = identity.name,
                    deviceModel = identity.deviceModel,
                    token = identity.token,
                    ip = identity.ip ?: remoteIp,
                    port = identity.port,
                    peerKind = identity.kind
                )
            )
        }

        writeJson(
            output,
            200,
            JSONObject()
                .put("ok", true)
                .put("item", repository.transferToJson(savedItem))
        )
    }

    private fun receiveRawUpload(
        req: HttpRequest,
        identity: ContactRepository.ActivePeerIdentity,
        remoteIp: String,
        input: BufferedInputStream,
        fileName: String,
        mimeType: String,
        saveToGallery: Boolean
    ): TransferItem? {
        val handle = MediaSaver.openDestination(context, fileName, mimeType, saveToGallery)
        var bytesWritten = 0L
        var success = false
        try {
            bytesWritten = copyRequestBody(input, req, handle.outputStream)
            success = bytesWritten > 0L
        } catch (e: Exception) {
            Log.e(TAG, "Raw upload failed: ${e.message}")
            success = false
        } finally {
            handle.finalizeBlock(success)
        }
        if (!success) return null

        return TransferItem(
            id = UUID.randomUUID().toString(),
            direction = TransferDirection.INCOMING,
            kind = TransferKind.FILE,
            contactId = identity.id,
            contactName = identity.name,
            peerModel = identity.deviceModel,
            peerIp = identity.ip ?: remoteIp,
            peerPort = identity.port,
            peerKind = identity.kind,
            peerToken = identity.token,
            isFromTrustedContact = identity.isTrusted,
            fileName = handle.displayName,
            mimeType = mimeType,
            sizeBytes = bytesWritten,
            localPath = handle.filePath,
            contentUri = handle.contentUri?.toString(),
            status = TransferStatus.COMPLETED
        )
    }

    private fun receiveMultipartUpload(
        req: HttpRequest,
        identity: ContactRepository.ActivePeerIdentity,
        remoteIp: String,
        input: BufferedInputStream,
        saveToGallery: Boolean
    ): TransferItem? {
        val boundary = req.contentType.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("boundary=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim('"')
            ?: return null

        val boundaryBytes = "--$boundary".toByteArray(Charsets.ISO_8859_1)
        val bodyBytes = ByteArrayOutputStream()
        copyRequestBody(input, req, bodyBytes)
        val raw = bodyBytes.toByteArray()

        val firstPos = indexOfBytes(raw, boundaryBytes, 0)
        if (firstPos < 0) return null
        val headerStart = firstPos + boundaryBytes.size + 2
        val headerEnd = indexOfBytes(raw, "\r\n\r\n".toByteArray(Charsets.ISO_8859_1), headerStart)
        if (headerEnd < 0) return null

        val partHeaders = String(raw, headerStart, headerEnd - headerStart, Charsets.UTF_8)
        val contentStart = headerEnd + 4
        val nextBoundary = indexOfBytes(raw, ("\r\n--$boundary").toByteArray(Charsets.ISO_8859_1), contentStart)
        if (nextBoundary < 0) return null

        val fileName = parseFilenameFromDisposition(partHeaders) ?: "peer_file_${System.currentTimeMillis()}"
        val partMime = Regex("Content-Type:\\s*([^\\r\\n;]+)", RegexOption.IGNORE_CASE)
            .find(partHeaders)?.groupValues?.get(1)?.trim()
            ?: ContactRepository.guessMimeFromName(fileName)

        val fileLen = nextBoundary - contentStart
        if (fileLen <= 0) return null

        val handle = MediaSaver.openDestination(context, fileName, partMime, saveToGallery)
        var success = false
        try {
            handle.outputStream.write(raw, contentStart, fileLen)
            success = true
        } finally {
            handle.finalizeBlock(success)
        }

        return TransferItem(
            id = UUID.randomUUID().toString(),
            direction = TransferDirection.INCOMING,
            kind = TransferKind.FILE,
            contactId = identity.id,
            contactName = identity.name,
            peerModel = identity.deviceModel,
            peerIp = identity.ip ?: remoteIp,
            peerPort = identity.port,
            peerKind = identity.kind,
            peerToken = identity.token,
            isFromTrustedContact = identity.isTrusted,
            fileName = handle.displayName,
            mimeType = partMime,
            sizeBytes = fileLen.toLong(),
            localPath = handle.filePath,
            contentUri = handle.contentUri?.toString(),
            status = TransferStatus.COMPLETED
        )
    }

    private suspend fun handleIncomingText(
        req: HttpRequest,
        identity: ContactRepository.ActivePeerIdentity,
        remoteIp: String,
        input: BufferedInputStream,
        output: OutputStream
    ) {
        if (identity.isTrusted) repository.touchContact(identity.id)
        val rawBody = readBodyString(input, req, maxBytes = 2 * 1024 * 1024)
        val text = runCatching { JSONObject(rawBody).optString("text", "") }
            .getOrDefault(rawBody)
            .trim()

        if (text.isEmpty()) {
            writeError(output, 400, "文本内容为空")
            return
        }

        if (!identity.autoAccept) {
            val reqId = UUID.randomUUID().toString()
            val approved = withTimeoutOrNull(60_000L) {
                repository.requestIncomingApproval(
                    IncomingApprovalRequest(
                        id = reqId,
                        contactName = identity.name,
                        fileName = text.take(40),
                        sizeBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
                        kind = TransferKind.TEXT
                    )
                )
            } ?: false
            if (!approved) {
                writeError(output, 403, "安卓端已拒绝接收该文本")
                return
            }
        }

        if (repository.settings.value.autoCopyIncomingText) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("AirBridge", text))
            }
        }

        val item = TransferItem(
            id = UUID.randomUUID().toString(),
            direction = TransferDirection.INCOMING,
            kind = TransferKind.TEXT,
            contactId = identity.id,
            contactName = identity.name,
            peerModel = identity.deviceModel,
            peerIp = identity.ip ?: remoteIp,
            peerPort = identity.port,
            peerKind = identity.kind,
            peerToken = identity.token,
            isFromTrustedContact = identity.isTrusted,
            fileName = "文本消息",
            mimeType = "text/plain",
            sizeBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
            textContent = text,
            status = TransferStatus.COMPLETED
        )
        repository.addTransfer(item)
        onIncomingTransferSaved(item)

        if (!identity.isTrusted) {
            repository.offerAddContactAfterTransfer(
                PostTransferContactPrompt(
                    peerId = identity.id,
                    peerName = identity.name,
                    deviceModel = identity.deviceModel,
                    token = identity.token,
                    ip = identity.ip ?: remoteIp,
                    port = identity.port,
                    peerKind = identity.kind
                )
            )
        }

        writeJson(output, 200, JSONObject().put("ok", true).put("item", repository.transferToJson(item)))
    }

    private fun handleDownload(
        req: HttpRequest,
        identity: ContactRepository.ActivePeerIdentity,
        itemId: String,
        output: OutputStream
    ) {
        val item = repository.getTransferById(itemId)
        if (item == null || (item.contactId != identity.id && item.contactId != "*" && item.direction != TransferDirection.OUTGOING)) {
            writeError(output, 404, "文件不存在或已被清理")
            return
        }

        val localFile = item.localPath?.let { File(it) }?.takeIf { it.exists() }
        val uri = item.contentUri?.let { runCatching { Uri.parse(it) }.getOrNull() }

        val totalLen = when {
            localFile != null -> localFile.length()
            uri != null -> runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: item.sizeBytes
            }.getOrDefault(item.sizeBytes).coerceAtLeast(0L)
            else -> {
                writeError(output, 404, "源文件已移动或不可读取")
                return
            }
        }

        val rangeHeader = req.headers["range"]
        var start = 0L
        var end = (totalLen - 1L).coerceAtLeast(0L)
        var partial = false

        if (rangeHeader != null && rangeHeader.startsWith("bytes=") && totalLen > 0L) {
            val parts = rangeHeader.removePrefix("bytes=").split('-')
            val parsedStart = parts.getOrNull(0)?.toLongOrNull()
            val parsedEnd = parts.getOrNull(1)?.toLongOrNull()
            if (parsedStart != null) {
                start = parsedStart.coerceIn(0L, totalLen - 1L)
                end = (parsedEnd ?: (totalLen - 1L)).coerceIn(start, totalLen - 1L)
                partial = true
            }
        }

        val contentLen = if (totalLen > 0L) (end - start + 1L).coerceAtLeast(0L) else -1L
        val encodedName = encodeUrl(item.fileName).replace("+", "%20")
        val isInline = req.query["inline"] == "1"
        val dispositionType = if (isInline) "inline" else "attachment"

        val headers = buildString {
            if (partial) {
                append("HTTP/1.1 206 Partial Content\r\n")
                append("Content-Range: bytes $start-$end/$totalLen\r\n")
            } else {
                append("HTTP/1.1 200 OK\r\n")
            }
            append("Content-Type: ${item.mimeType}\r\n")
            if (contentLen >= 0L) {
                append("Content-Length: $contentLen\r\n")
                append("Accept-Ranges: bytes\r\n")
            }
            append("Content-Disposition: $dispositionType; filename*=UTF-8''$encodedName\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.UTF_8))

        val buf = ByteArray(64 * 1024)
        if (localFile != null) {
            RandomAccessFile(localFile, "r").use { raf ->
                raf.seek(start)
                var remaining = contentLen
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = raf.read(buf, 0, toRead)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    remaining -= read
                }
            }
        } else if (uri != null) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                if (start > 0L) {
                    var toSkip = start
                    while (toSkip > 0L) {
                        val skipped = stream.skip(toSkip)
                        if (skipped <= 0L) break
                        toSkip -= skipped
                    }
                }
                var remaining = if (contentLen >= 0L) contentLen else Long.MAX_VALUE
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = stream.read(buf, 0, toRead)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    remaining -= read
                }
            }
        }
        output.flush()
    }

    private fun parseHttpRequestHeader(input: BufferedInputStream): HttpRequest? {
        val requestLine = readAsciiLine(input) ?: return null
        if (requestLine.isBlank()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null

        val method = parts[0].uppercase(Locale.US)
        val rawTarget = parts[1]
        val qIdx = rawTarget.indexOf('?')
        val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
        val query = mutableMapOf<String, String>()
        if (qIdx >= 0 && qIdx + 1 < rawTarget.length) {
            rawTarget.substring(qIdx + 1).split('&').forEach { pair ->
                val kv = pair.split('=', limit = 2)
                if (kv[0].isNotBlank()) {
                    query[decodeUrl(kv[0])] = decodeUrl(kv.getOrElse(1) { "" })
                }
            }
        }

        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[key] = value
            }
        }

        return HttpRequest(method, path, query, headers)
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("UTF-8")
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun copyRequestBody(
        input: BufferedInputStream,
        req: HttpRequest,
        output: OutputStream
    ): Long {
        val buf = ByteArray(64 * 1024)
        var total = 0L

        if (req.isChunked) {
            while (true) {
                val sizeLine = readAsciiLine(input) ?: break
                val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                if (chunkSize == 0) {
                    readAsciiLine(input)
                    break
                }
                var remaining = chunkSize
                while (remaining > 0) {
                    val read = input.read(buf, 0, minOf(buf.size, remaining))
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    remaining -= read
                    total += read
                }
                readAsciiLine(input)
            }
        } else if (req.contentLength >= 0L) {
            var remaining = req.contentLength
            while (remaining > 0L) {
                val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (read <= 0) break
                output.write(buf, 0, read)
                remaining -= read
                total += read
            }
        }
        output.flush()
        return total
    }

    private fun readBodyString(input: BufferedInputStream, req: HttpRequest, maxBytes: Int): String {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        if (req.isChunked) {
            copyRequestBody(input, req, baos)
        } else if (req.contentLength > 0L) {
            var remaining = minOf(req.contentLength, maxBytes.toLong())
            while (remaining > 0L) {
                val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (read <= 0) break
                baos.write(buf, 0, read)
                remaining -= read
            }
        }
        return baos.toString("UTF-8")
    }

    private fun writeJson(output: OutputStream, status: Int, json: JSONObject) {
        val reason = if (status in 200..299) "OK" else "Error"
        writeResponse(
            output,
            status,
            reason,
            "application/json; charset=utf-8",
            json.toString().toByteArray(Charsets.UTF_8)
        )
    }

    private fun writeError(output: OutputStream, status: Int, message: String) {
        writeJson(output, status, JSONObject().put("ok", false).put("error", message))
    }

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status $reason\r\n")
        sb.append("Content-Type: $contentType\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("X-Frame-Options: DENY\r\n")
        extraHeaders.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun parseFilenameFromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val utf8Match = Regex("filename\\*=UTF-8''([^;\\r\\n]+)", RegexOption.IGNORE_CASE).find(header)
        if (utf8Match != null) return decodeUrl(utf8Match.groupValues[1].trim())
        val plainMatch = Regex("filename=\"?([^\"\\r\\n;]+)\"?", RegexOption.IGNORE_CASE).find(header)
        return plainMatch?.groupValues?.get(1)?.trim()
    }

    private fun defaultFileNameForMime(mime: String): String {
        val ext = when (mime.substringBefore(';').trim().lowercase(Locale.US)) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/heic" -> "heic"
            "video/mp4" -> "mp4"
            "video/quicktime" -> "mov"
            "application/pdf" -> "pdf"
            "text/plain" -> "txt"
            else -> "bin"
        }
        return "iPhone_${System.currentTimeMillis()}.$ext"
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, fromIndex: Int): Int {
        outer@ for (i in fromIndex..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun decodeUrl(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun encodeUrl(value: String): String =
        runCatching { URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)

    private fun renderTouchIconPng(): ByteArray {
        val size = 180
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                Color.parseColor("#0A84FF"),
                Color.parseColor("#2563EB"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), 38f, 38f, bgPaint)

        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 11f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawArc(RectF(36f, 38f, 144f, 146f), 145f, 250f, false, arcPaint)
        canvas.drawArc(RectF(56f, 58f, 124f, 126f), 145f, 250f, false, arcPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        canvas.drawCircle(90f, 92f, 12f, dotPaint)

        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        return baos.toByteArray()
    }

    companion object {
        private const val TAG = "HttpBridgeServer"
    }
}
