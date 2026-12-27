package com.airbridge.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.airbridge.app.model.AppSettings
import com.airbridge.app.model.IncomingApprovalRequest
import com.airbridge.app.model.PairingSession
import com.airbridge.app.model.ServerRuntimeState
import com.airbridge.app.model.TransferDirection
import com.airbridge.app.model.TransferItem
import com.airbridge.app.model.TransferKind
import com.airbridge.app.model.TransferStatus
import com.airbridge.app.model.TrustedContact
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ContactRepository(private val context: Context) {

    private val stateFile = File(context.filesDir, "airbridge_state.json")
    val outboxDir: File = File(context.filesDir, "outbox").apply { mkdirs() }
    private val secureRandom = SecureRandom()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _contacts = MutableStateFlow<List<TrustedContact>>(emptyList())
    val contacts: StateFlow<List<TrustedContact>> = _contacts.asStateFlow()

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val _pairingSession = MutableStateFlow<PairingSession?>(null)
    val pairingSession: StateFlow<PairingSession?> = _pairingSession.asStateFlow()

    private val _runtimeState = MutableStateFlow(ServerRuntimeState())
    val runtimeState: StateFlow<ServerRuntimeState> = _runtimeState.asStateFlow()

    private val _pendingApprovals = MutableStateFlow<List<IncomingApprovalRequest>>(emptyList())
    val pendingApprovals: StateFlow<List<IncomingApprovalRequest>> = _pendingApprovals.asStateFlow()

    // Emits contactId (or "*" for all contacts) whenever SSE clients should receive a refresh event
    private val _sseEvents = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 64)
    val sseEvents: SharedFlow<Pair<String, String>> = _sseEvents.asSharedFlow()

    private val approvalWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val lock = Any()

    init {
        loadFromDisk()
    }

    fun updateRuntimeState(transform: (ServerRuntimeState) -> ServerRuntimeState) {
        _runtimeState.update(transform)
    }

    fun markContactOnline(contactId: String, online: Boolean) {
        _runtimeState.update { state ->
            val next = if (online) state.onlineContactIds + contactId else state.onlineContactIds - contactId
            state.copy(onlineContactIds = next)
        }
        if (online) {
            touchContact(contactId)
        }
    }

    fun startPairingSession(): PairingSession {
        val code = (100000 + secureRandom.nextInt(900000)).toString()
        val session = PairingSession(code = code)
        _pairingSession.value = session
        return session
    }

    fun clearPairingSession() {
        _pairingSession.value = null
    }

    fun completePairing(code: String, deviceName: String, deviceModel: String): TrustedContact? {
        synchronized(lock) {
            val current = _pairingSession.value ?: return null
            if (current.isExpired() || current.code != code.trim()) {
                return null
            }
            val cleanName = deviceName.trim().ifBlank { "我的 iPhone" }
            val cleanModel = deviceModel.trim().ifBlank { "iPhone · Safari" }

            // Reuse existing contact if same name & model to avoid duplicate entries on re-pair
            val existing = _contacts.value.firstOrNull {
                it.name.equals(cleanName, ignoreCase = true)
            }

            val tokenBytes = ByteArray(24)
            secureRandom.nextBytes(tokenBytes)
            val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)
            val now = System.currentTimeMillis()

            val contact = if (existing != null) {
                existing.copy(
                    deviceModel = cleanModel,
                    token = token,
                    lastSeenAt = now
                )
            } else {
                TrustedContact(
                    id = UUID.randomUUID().toString(),
                    name = cleanName,
                    deviceModel = cleanModel,
                    token = token,
                    autoAccept = true,
                    isDefaultTarget = _contacts.value.isEmpty(),
                    createdAt = now,
                    lastSeenAt = now
                )
            }

            _contacts.update { list ->
                if (existing != null) {
                    list.map { if (it.id == existing.id) contact else it }
                } else {
                    list + contact
                }
            }
            // Keep pairing session cleared after successful pair so code is one-time
            _pairingSession.value = null
            saveToDisk()
            return contact
        }
    }

    fun findContactByToken(token: String?): TrustedContact? {
        if (token.isNullOrBlank()) return null
        return _contacts.value.firstOrNull { it.token == token }
    }

    fun touchContact(contactId: String) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            _contacts.update { list ->
                list.map { if (it.id == contactId) it.copy(lastSeenAt = now) else it }
            }
            saveToDisk()
        }
    }

    fun updateContact(contactId: String, transform: (TrustedContact) -> TrustedContact) {
        synchronized(lock) {
            _contacts.update { list ->
                list.map { if (it.id == contactId) transform(it) else it }
            }
            saveToDisk()
        }
    }

    fun setDefaultContact(contactId: String) {
        synchronized(lock) {
            _contacts.update { list ->
                list.map { it.copy(isDefaultTarget = it.id == contactId) }
            }
            saveToDisk()
        }
    }

    fun removeContact(contactId: String) {
        synchronized(lock) {
            val remaining = _contacts.value.filterNot { it.id == contactId }
            val normalized = if (remaining.isNotEmpty() && remaining.none { it.isDefaultTarget }) {
                remaining.mapIndexed { idx, c -> c.copy(isDefaultTarget = idx == 0) }
            } else {
                remaining
            }
            _contacts.value = normalized
            markContactOnline(contactId, false)
            saveToDisk()
        }
        notifySse(contactId, JSONObject().put("type", "revoked").toString())
    }

    fun getDefaultContact(): TrustedContact? {
        val list = _contacts.value
        return list.firstOrNull { it.isDefaultTarget } ?: list.firstOrNull()
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        synchronized(lock) {
            _settings.update(transform)
            saveToDisk()
        }
    }

    fun addTransfer(item: TransferItem) {
        synchronized(lock) {
            _transfers.update { list ->
                (listOf(item) + list).take(200)
            }
            saveToDisk()
        }
        if (item.direction == TransferDirection.OUTGOING) {
            notifySse(
                item.contactId,
                JSONObject()
                    .put("type", "new_item")
                    .put("item", transferToJson(item))
                    .toString()
            )
        }
    }

    fun markItemDownloaded(itemId: String, contactId: String) {
        synchronized(lock) {
            _transfers.update { list ->
                list.map {
                    if (it.id == itemId && it.contactId == contactId) {
                        it.copy(downloadedByPeer = true, status = TransferStatus.COMPLETED)
                    } else it
                }
            }
            saveToDisk()
        }
    }

    fun deleteTransfer(itemId: String) {
        synchronized(lock) {
            val target = _transfers.value.firstOrNull { it.id == itemId }
            if (target?.direction == TransferDirection.OUTGOING && !target.localPath.isNullOrBlank()) {
                runCatching { File(target.localPath).delete() }
            }
            _transfers.update { list -> list.filterNot { it.id == itemId } }
            saveToDisk()
        }
    }

    fun queueOutgoingText(contact: TrustedContact, text: String): TransferItem {
        val item = TransferItem(
            id = UUID.randomUUID().toString(),
            direction = TransferDirection.OUTGOING,
            kind = TransferKind.TEXT,
            contactId = contact.id,
            contactName = contact.name,
            fileName = "文本消息",
            mimeType = "text/plain",
            sizeBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
            textContent = text,
            status = TransferStatus.READY_FOR_IPHONE
        )
        addTransfer(item)
        return item
    }

    fun queueOutgoingUri(contact: TrustedContact, uri: Uri): TransferItem? {
        val resolver = context.contentResolver
        var displayName = "shared_${System.currentTimeMillis()}"
        var size = -1L

        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                    displayName = c.getString(nameIdx)
                }
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                    size = c.getLong(sizeIdx)
                }
            }
        }

        val mimeType = resolver.getType(uri) ?: guessMimeFromName(displayName)
        val itemId = UUID.randomUUID().toString()
        val safeFileName = displayName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
        val destFile = File(outboxDir, "${itemId}_$safeFileName")

        resolver.openInputStream(uri)?.use { input ->
            destFile.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    total += read
                }
                if (size <= 0L) size = total
            }
        } ?: return null

        val item = TransferItem(
            id = itemId,
            direction = TransferDirection.OUTGOING,
            kind = TransferKind.FILE,
            contactId = contact.id,
            contactName = contact.name,
            fileName = displayName,
            mimeType = mimeType,
            sizeBytes = destFile.length(),
            localPath = destFile.absolutePath,
            contentUri = uri.toString(),
            status = TransferStatus.READY_FOR_IPHONE
        )
        addTransfer(item)
        return item
    }

    fun getOutgoingItemsForContact(contactId: String): List<TransferItem> {
        return _transfers.value.filter {
            it.contactId == contactId && it.direction == TransferDirection.OUTGOING
        }
    }

    fun getTransferById(itemId: String): TransferItem? {
        return _transfers.value.firstOrNull { it.id == itemId }
    }

    suspend fun requestIncomingApproval(request: IncomingApprovalRequest): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        approvalWaiters[request.id] = deferred
        _pendingApprovals.update { it + request }
        return try {
            deferred.await()
        } finally {
            approvalWaiters.remove(request.id)
            _pendingApprovals.update { list -> list.filterNot { it.id == request.id } }
        }
    }

    fun resolveIncomingApproval(requestId: String, approved: Boolean) {
        approvalWaiters.remove(requestId)?.complete(approved)
        _pendingApprovals.update { list -> list.filterNot { it.id == requestId } }
    }

    fun notifySse(contactId: String, jsonPayload: String) {
        _sseEvents.tryEmit(contactId to jsonPayload)
    }

    fun transferToJson(item: TransferItem): JSONObject {
        return JSONObject()
            .put("id", item.id)
            .put("direction", item.direction.name)
            .put("kind", item.kind.name)
            .put("contactId", item.contactId)
            .put("contactName", item.contactName)
            .put("fileName", item.fileName)
            .put("mimeType", item.mimeType)
            .put("sizeBytes", item.sizeBytes)
            .put("textContent", item.textContent ?: JSONObject.NULL)
            .put("status", item.status.name)
            .put("createdAt", item.createdAt)
            .put("downloadedByPeer", item.downloadedByPeer)
    }

    private fun saveToDisk() {
        runCatching {
            val root = JSONObject()
            val s = _settings.value
            root.put(
                "settings",
                JSONObject()
                    .put("deviceName", s.deviceName)
                    .put("mdnsAlias", s.mdnsAlias)
                    .put("port", s.port)
                    .put("autoSavePhotosToGallery", s.autoSavePhotosToGallery)
                    .put("autoCopyIncomingText", s.autoCopyIncomingText)
            )

            val contactsArr = JSONArray()
            _contacts.value.forEach { c ->
                contactsArr.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("name", c.name)
                        .put("deviceModel", c.deviceModel)
                        .put("token", c.token)
                        .put("autoAccept", c.autoAccept)
                        .put("isDefaultTarget", c.isDefaultTarget)
                        .put("createdAt", c.createdAt)
                        .put("lastSeenAt", c.lastSeenAt)
                )
            }
            root.put("contacts", contactsArr)

            val transfersArr = JSONArray()
            _transfers.value.forEach { t ->
                transfersArr.put(
                    JSONObject()
                        .put("id", t.id)
                        .put("direction", t.direction.name)
                        .put("kind", t.kind.name)
                        .put("contactId", t.contactId)
                        .put("contactName", t.contactName)
                        .put("fileName", t.fileName)
                        .put("mimeType", t.mimeType)
                        .put("sizeBytes", t.sizeBytes)
                        .put("textContent", t.textContent ?: JSONObject.NULL)
                        .put("localPath", t.localPath ?: JSONObject.NULL)
                        .put("contentUri", t.contentUri ?: JSONObject.NULL)
                        .put("status", t.status.name)
                        .put("createdAt", t.createdAt)
                        .put("downloadedByPeer", t.downloadedByPeer)
                )
            }
            root.put("transfers", transfersArr)

            val tmp = File(context.filesDir, "airbridge_state.json.tmp")
            tmp.writeText(root.toString(2), Charsets.UTF_8)
            tmp.renameTo(stateFile)
        }
    }

    private fun loadFromDisk() {
        if (!stateFile.exists()) return
        runCatching {
            val root = JSONObject(stateFile.readText(Charsets.UTF_8))
            root.optJSONObject("settings")?.let { s ->
                _settings.value = AppSettings(
                    deviceName = s.optString("deviceName", AppSettings().deviceName),
                    mdnsAlias = s.optString("mdnsAlias", "airbridge"),
                    port = s.optInt("port", 8765),
                    autoSavePhotosToGallery = s.optBoolean("autoSavePhotosToGallery", true),
                    autoCopyIncomingText = s.optBoolean("autoCopyIncomingText", true)
                )
            }

            val loadedContacts = mutableListOf<TrustedContact>()
            root.optJSONArray("contacts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    loadedContacts += TrustedContact(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        deviceModel = o.optString("deviceModel", "iPhone"),
                        token = o.getString("token"),
                        autoAccept = o.optBoolean("autoAccept", true),
                        isDefaultTarget = o.optBoolean("isDefaultTarget", i == 0),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                        lastSeenAt = o.optLong("lastSeenAt", System.currentTimeMillis())
                    )
                }
            }
            _contacts.value = loadedContacts

            val loadedTransfers = mutableListOf<TransferItem>()
            root.optJSONArray("transfers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    loadedTransfers += TransferItem(
                        id = o.getString("id"),
                        direction = runCatching { TransferDirection.valueOf(o.getString("direction")) }
                            .getOrDefault(TransferDirection.INCOMING),
                        kind = runCatching { TransferKind.valueOf(o.getString("kind")) }
                            .getOrDefault(TransferKind.FILE),
                        contactId = o.optString("contactId", ""),
                        contactName = o.optString("contactName", "iPhone"),
                        fileName = o.optString("fileName", "file"),
                        mimeType = o.optString("mimeType", "application/octet-stream"),
                        sizeBytes = o.optLong("sizeBytes", 0L),
                        textContent = o.optString("textContent").takeIf { it.isNotEmpty() && it != "null" },
                        localPath = o.optString("localPath").takeIf { it.isNotEmpty() && it != "null" },
                        contentUri = o.optString("contentUri").takeIf { it.isNotEmpty() && it != "null" },
                        status = runCatching { TransferStatus.valueOf(o.getString("status")) }
                            .getOrDefault(TransferStatus.COMPLETED),
                        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                        downloadedByPeer = o.optBoolean("downloadedByPeer", false)
                    )
                }
            }
            _transfers.value = loadedTransfers
        }
    }

    companion object {
        fun guessMimeFromName(fileName: String): String {
            return when (fileName.substringAfterLast('.', "").lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "heic" -> "image/heic"
                "heif" -> "image/heif"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "mp4", "m4v" -> "video/mp4"
                "mov" -> "video/quicktime"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "wav" -> "audio/wav"
                "pdf" -> "application/pdf"
                "zip" -> "application/zip"
                "txt" -> "text/plain"
                else -> "application/octet-stream"
            }
        }
    }
}
