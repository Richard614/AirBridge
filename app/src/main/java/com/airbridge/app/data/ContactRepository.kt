package com.airbridge.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.airbridge.app.model.AppSettings
import com.airbridge.app.model.IncomingApprovalRequest
import com.airbridge.app.model.NearbyPeer
import com.airbridge.app.model.NearbyPeerKind
import com.airbridge.app.model.PairingSession
import com.airbridge.app.model.PostTransferContactPrompt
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

    data class ActivePeerIdentity(
        val id: String,
        val name: String,
        val deviceModel: String,
        val token: String,
        val ip: String?,
        val port: Int?,
        val kind: NearbyPeerKind,
        val isTrusted: Boolean,
        val autoAccept: Boolean
    )

    private val stateFile = File(context.filesDir, "airbridge_state.json")
    val outboxDir: File = File(context.filesDir, "outbox").apply { mkdirs() }
    private val secureRandom = SecureRandom()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _contacts = MutableStateFlow<List<TrustedContact>>(emptyList())
    val contacts: StateFlow<List<TrustedContact>> = _contacts.asStateFlow()

    private val _nearbyPeers = MutableStateFlow<List<NearbyPeer>>(emptyList())
    val nearbyPeers: StateFlow<List<NearbyPeer>> = _nearbyPeers.asStateFlow()

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val _pairingSession = MutableStateFlow<PairingSession?>(null)
    val pairingSession: StateFlow<PairingSession?> = _pairingSession.asStateFlow()

    private val _runtimeState = MutableStateFlow(ServerRuntimeState())
    val runtimeState: StateFlow<ServerRuntimeState> = _runtimeState.asStateFlow()

    private val _pendingApprovals = MutableStateFlow<List<IncomingApprovalRequest>>(emptyList())
    val pendingApprovals: StateFlow<List<IncomingApprovalRequest>> = _pendingApprovals.asStateFlow()

    private val _postTransferPrompt = MutableStateFlow<PostTransferContactPrompt?>(null)
    val postTransferPrompt: StateFlow<PostTransferContactPrompt?> = _postTransferPrompt.asStateFlow()

    // Ephemeral guest sessions (browser opened directly without QR scan!)
    private val guestSessionsByToken = ConcurrentHashMap<String, NearbyPeer>()

    // Emits peerId/contactId (or "*") whenever SSE clients should receive an event
    private val _sseEvents = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 64)
    val sseEvents: SharedFlow<Pair<String, String>> = _sseEvents.asSharedFlow()

    private val approvalWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val lock = Any()

    init {
        // Sweep any legacy cached outbox files from earlier versions so zero junk accumulates
        runCatching { outboxDir.listFiles()?.forEach { it.delete() } }
        loadFromDisk()
    }

    fun updateRuntimeState(transform: (ServerRuntimeState) -> ServerRuntimeState) {
        _runtimeState.update(transform)
    }

    fun markContactOnline(peerId: String, online: Boolean) {
        _runtimeState.update { state ->
            val next = if (online) state.onlineContactIds + peerId else state.onlineContactIds - peerId
            state.copy(onlineContactIds = next)
        }
        if (online) {
            touchContact(peerId)
        }
    }

    /**
     * Zero-QR guest check-in: any iPhone/Mac on the LAN can open the page and immediately appear
     * in Android's Nearby Devices list without scanning a QR code or entering a pairing PIN.
     */
    fun registerOrRefreshGuest(
        existingToken: String?,
        deviceName: String,
        deviceModel: String,
        remoteIp: String
    ): ActivePeerIdentity {
        // If already a permanent TrustedContact, return it directly!
        findContactByToken(existingToken)?.let { c ->
            updateContact(c.id) { it.copy(lastIp = remoteIp, lastSeenAt = System.currentTimeMillis()) }
            upsertNearbyPeer(
                NearbyPeer(
                    id = c.id,
                    name = c.name,
                    deviceModel = c.deviceModel,
                    ip = remoteIp,
                    port = 0,
                    kind = NearbyPeerKind.WEB_SESSION,
                    token = c.token,
                    isTrustedContact = true,
                    contactId = c.id
                )
            )
            return ActivePeerIdentity(
                id = c.id,
                name = c.name,
                deviceModel = c.deviceModel,
                token = c.token,
                ip = remoteIp,
                port = null,
                kind = NearbyPeerKind.WEB_SESSION,
                isTrusted = true,
                autoAccept = c.autoAccept
            )
        }

        val cleanName = deviceName.trim().ifBlank { "附近设备" }
        val cleanModel = deviceModel.trim().ifBlank { "Apple Device" }

        val existingGuest = existingToken?.let { guestSessionsByToken[it] }
        val token = existingGuest?.token ?: generateToken()
        val guestId = existingGuest?.id ?: "guest_${UUID.randomUUID().toString().take(8)}"

        val peer = NearbyPeer(
            id = guestId,
            name = cleanName,
            deviceModel = cleanModel,
            ip = remoteIp,
            port = 0,
            kind = NearbyPeerKind.WEB_SESSION,
            token = token,
            isTrustedContact = false,
            contactId = null,
            lastSeenAt = System.currentTimeMillis()
        )
        guestSessionsByToken[token] = peer
        upsertNearbyPeer(peer)

        return ActivePeerIdentity(
            id = peer.id,
            name = peer.name,
            deviceModel = peer.deviceModel,
            token = token,
            ip = remoteIp,
            port = null,
            kind = NearbyPeerKind.WEB_SESSION,
            isTrusted = false,
            autoAccept = false
        )
    }

    fun resolveIdentityByToken(token: String?): ActivePeerIdentity? {
        if (token.isNullOrBlank()) return null
        findContactByToken(token)?.let { c ->
            return ActivePeerIdentity(
                id = c.id,
                name = c.name,
                deviceModel = c.deviceModel,
                token = c.token,
                ip = c.lastIp,
                port = c.peerPort,
                kind = c.peerKind,
                isTrusted = true,
                autoAccept = c.autoAccept
            )
        }
        guestSessionsByToken[token]?.let { g ->
            return ActivePeerIdentity(
                id = g.id,
                name = g.name,
                deviceModel = g.deviceModel,
                token = token,
                ip = g.ip,
                port = g.port.takeIf { it > 0 },
                kind = g.kind,
                isTrusted = false,
                autoAccept = false
            )
        }
        return null
    }

    fun upsertNearbyPeer(peer: NearbyPeer) {
        _nearbyPeers.update { list ->
            val now = System.currentTimeMillis()
            val updatedPeer = peer.copy(lastSeenAt = now)
            // Prefer stronger peer kind on same IP (MAC_AGENT or WEB_SESSION replaces passive APPLE_MDNS)
            val filtered = list.filterNot { existing ->
                existing.id == peer.id ||
                    (existing.ip == peer.ip && existing.kind == NearbyPeerKind.APPLE_MDNS && peer.kind != NearbyPeerKind.APPLE_MDNS)
            }
            // Don't let passive APPLE_MDNS overwrite an active MAC_AGENT or WEB_SESSION on the same IP
            if (peer.kind == NearbyPeerKind.APPLE_MDNS &&
                filtered.any { it.ip == peer.ip && it.kind != NearbyPeerKind.APPLE_MDNS }
            ) {
                filtered
            } else {
                (listOf(updatedPeer) + filtered).sortedByDescending {
                    when (it.kind) {
                        NearbyPeerKind.MAC_AGENT -> 3
                        NearbyPeerKind.WEB_SESSION -> 2
                        NearbyPeerKind.APPLE_MDNS -> 1
                    }
                }
            }
        }
    }

    fun pruneStaleNearbyPeers(maxAgeMs: Long) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        val onlineIds = _runtimeState.value.onlineContactIds
        _nearbyPeers.update { list ->
            list.filter { peer ->
                peer.lastSeenAt >= cutoff || onlineIds.contains(peer.id)
            }
        }
    }

    fun findContactByPeerIdOrIp(peerId: String, ip: String): TrustedContact? {
        return _contacts.value.firstOrNull {
            it.id == peerId || it.token == peerId || (!it.lastIp.isNullOrBlank() && it.lastIp == ip)
        }
    }

    /**
     * Prompts the user after completing a transfer with an untrusted/nearby device
     * to optionally save it as a permanent Trusted Contact.
     */
    fun offerAddContactAfterTransfer(prompt: PostTransferContactPrompt) {
        val alreadyTrusted = _contacts.value.any {
            it.id == prompt.peerId || it.token == prompt.token ||
                (!prompt.ip.isNullOrBlank() && it.lastIp == prompt.ip && it.name == prompt.peerName)
        }
        if (!alreadyTrusted) {
            _postTransferPrompt.value = prompt
        }
    }

    fun dismissPostTransferPrompt() {
        _postTransferPrompt.value = null
    }

    fun promoteToTrustedContact(
        peerId: String,
        name: String,
        deviceModel: String,
        token: String?,
        ip: String?,
        port: Int?,
        peerKind: NearbyPeerKind
    ): TrustedContact {
        val cleanName = name.trim().ifBlank { "我的设备" }
        val finalToken = token?.takeIf { it.isNotBlank() } ?: generateToken()
        val now = System.currentTimeMillis()

        val contact = synchronized(lock) {
            val existing = _contacts.value.firstOrNull {
                it.token == finalToken || it.id == peerId
            }
            val result = if (existing != null) {
                existing.copy(
                    name = cleanName,
                    deviceModel = deviceModel,
                    lastIp = ip ?: existing.lastIp,
                    peerPort = port ?: existing.peerPort,
                    peerKind = peerKind,
                    autoAccept = true,
                    lastSeenAt = now
                )
            } else {
                TrustedContact(
                    id = peerId.ifBlank { UUID.randomUUID().toString() },
                    name = cleanName,
                    deviceModel = deviceModel,
                    token = finalToken,
                    lastIp = ip,
                    peerPort = port,
                    peerKind = peerKind,
                    autoAccept = true,
                    isDefaultTarget = _contacts.value.isEmpty(),
                    createdAt = now,
                    lastSeenAt = now
                )
            }

            _contacts.update { list ->
                if (existing != null) list.map { if (it.id == existing.id) result else it }
                else list + result
            }
            // Also mark transfers from this peer as trusted
            _transfers.update { list ->
                list.map { t ->
                    if (t.contactId == peerId || t.peerToken == finalToken) {
                        t.copy(contactId = result.id, contactName = result.name, isFromTrustedContact = true)
                    } else t
                }
            }
            saveToDisk()
            result
        }

        // Remove from ephemeral guest map and update nearby peer badge
        guestSessionsByToken.remove(finalToken)
        _nearbyPeers.update { list ->
            list.map { p ->
                if (p.id == peerId || p.token == finalToken) {
                    p.copy(
                        id = contact.id,
                        name = contact.name,
                        token = contact.token,
                        isTrustedContact = true,
                        contactId = contact.id
                    )
                } else p
            }
        }
        _postTransferPrompt.value = null

        notifySse(
            peerId,
            JSONObject()
                .put("type", "promoted")
                .put("contactId", contact.id)
                .put("contactName", contact.name)
                .put("autoAccept", true)
                .toString()
        )
        return contact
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

    fun completePairing(code: String, deviceName: String, deviceModel: String, remoteIp: String? = null): TrustedContact? {
        synchronized(lock) {
            val current = _pairingSession.value ?: return null
            if (current.isExpired() || current.code != code.trim()) {
                return null
            }
            val cleanName = deviceName.trim().ifBlank { "我的设备" }
            val cleanModel = deviceModel.trim().ifBlank { "Apple · Browser" }
            val existing = _contacts.value.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
            val token = generateToken()
            val now = System.currentTimeMillis()

            val contact = if (existing != null) {
                existing.copy(
                    deviceModel = cleanModel,
                    token = token,
                    lastIp = remoteIp ?: existing.lastIp,
                    lastSeenAt = now
                )
            } else {
                TrustedContact(
                    id = UUID.randomUUID().toString(),
                    name = cleanName,
                    deviceModel = cleanModel,
                    token = token,
                    lastIp = remoteIp,
                    autoAccept = true,
                    isDefaultTarget = _contacts.value.isEmpty(),
                    createdAt = now,
                    lastSeenAt = now
                )
            }

            _contacts.update { list ->
                if (existing != null) list.map { if (it.id == existing.id) contact else it }
                else list + contact
            }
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
            var changed = false
            _contacts.update { list ->
                list.map {
                    if (it.id == contactId) {
                        changed = true
                        it.copy(lastSeenAt = now)
                    } else it
                }
            }
            if (changed) saveToDisk()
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
        _nearbyPeers.update { list ->
            list.map { if (it.contactId == contactId || it.id == contactId) it.copy(isTrustedContact = false, contactId = null) else it }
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
            _transfers.update { list -> (listOf(item) + list).take(200) }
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

    fun markItemDownloaded(itemId: String, peerId: String) {
        synchronized(lock) {
            _transfers.update { list ->
                list.map {
                    if (it.id == itemId && it.contactId == peerId) {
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

    fun queueOutgoingText(targetId: String, targetName: String, text: String, isTrusted: Boolean): TransferItem {
        val item = TransferItem(
            id = UUID.randomUUID().toString(),
            direction = TransferDirection.OUTGOING,
            kind = TransferKind.TEXT,
            contactId = targetId,
            contactName = targetName,
            isFromTrustedContact = isTrusted,
            fileName = "文本消息",
            mimeType = "text/plain",
            sizeBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
            textContent = text,
            status = TransferStatus.READY_FOR_PEER
        )
        addTransfer(item)
        return item
    }

    fun queueOutgoingUri(targetId: String, targetName: String, uri: Uri, isTrusted: Boolean): TransferItem? {
        val resolver = context.contentResolver
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        var displayName = "shared_${System.currentTimeMillis()}"
        var size = -1L

        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !c.isNull(nameIdx)) displayName = c.getString(nameIdx)
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
            }
        }
        if (size < 0L) {
            size = runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
            }.getOrDefault(0L).coerceAtLeast(0L)
        }

        val mimeType = resolver.getType(uri) ?: guessMimeFromName(displayName)
        val itemId = UUID.randomUUID().toString()

        // Zero-copy! Stream directly from the original content:// URI without duplicating on storage.
        val item = TransferItem(
            id = itemId,
            direction = TransferDirection.OUTGOING,
            kind = TransferKind.FILE,
            contactId = targetId,
            contactName = targetName,
            isFromTrustedContact = isTrusted,
            fileName = displayName,
            mimeType = mimeType,
            sizeBytes = size,
            localPath = null,
            contentUri = uri.toString(),
            status = TransferStatus.READY_FOR_PEER
        )
        addTransfer(item)
        return item
    }

    fun getTransferById(itemId: String): TransferItem? = _transfers.value.firstOrNull { it.id == itemId }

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

    fun notifySse(peerId: String, jsonPayload: String) {
        _sseEvents.tryEmit(peerId to jsonPayload)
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

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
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
                    .put("remoteHost", s.remoteHost)
                    .put("remotePort", s.remotePort)
                    .put("remoteName", s.remoteName)
            )

            val contactsArr = JSONArray()
            _contacts.value.forEach { c ->
                contactsArr.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("name", c.name)
                        .put("deviceModel", c.deviceModel)
                        .put("token", c.token)
                        .put("lastIp", c.lastIp ?: JSONObject.NULL)
                        .put("peerPort", c.peerPort ?: JSONObject.NULL)
                        .put("peerKind", c.peerKind.name)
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
                        .put("peerModel", t.peerModel)
                        .put("peerIp", t.peerIp ?: JSONObject.NULL)
                        .put("peerPort", t.peerPort ?: JSONObject.NULL)
                        .put("peerKind", t.peerKind.name)
                        .put("peerToken", t.peerToken ?: JSONObject.NULL)
                        .put("isFromTrustedContact", t.isFromTrustedContact)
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
                    autoCopyIncomingText = s.optBoolean("autoCopyIncomingText", true),
                    remoteHost = s.optString("remoteHost", ""),
                    remotePort = s.optInt("remotePort", 8766),
                    remoteName = s.optString("remoteName", "")
                )
            }

            val loadedContacts = mutableListOf<TrustedContact>()
            root.optJSONArray("contacts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    loadedContacts += TrustedContact(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        deviceModel = o.optString("deviceModel", "Apple Device"),
                        token = o.getString("token"),
                        lastIp = o.optString("lastIp").takeIf { it.isNotEmpty() && it != "null" },
                        peerPort = if (o.has("peerPort") && !o.isNull("peerPort")) o.optInt("peerPort") else null,
                        peerKind = runCatching { NearbyPeerKind.valueOf(o.optString("peerKind", "WEB_SESSION")) }
                            .getOrDefault(NearbyPeerKind.WEB_SESSION),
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
                        contactName = o.optString("contactName", "附近设备"),
                        peerModel = o.optString("peerModel", "Apple Device"),
                        peerIp = o.optString("peerIp").takeIf { it.isNotEmpty() && it != "null" },
                        peerPort = if (o.has("peerPort") && !o.isNull("peerPort")) o.optInt("peerPort") else null,
                        peerKind = runCatching { NearbyPeerKind.valueOf(o.optString("peerKind", "WEB_SESSION")) }
                            .getOrDefault(NearbyPeerKind.WEB_SESSION),
                        peerToken = o.optString("peerToken").takeIf { it.isNotEmpty() && it != "null" },
                        isFromTrustedContact = o.optBoolean("isFromTrustedContact", true),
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
