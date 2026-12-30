package com.airbridge.app.model

import android.os.Build

enum class TransferDirection {
    INCOMING, // Peer (iPhone/Mac) -> Android
    OUTGOING  // Android -> Peer (iPhone/Mac)
}

enum class TransferKind {
    FILE,
    TEXT
}

enum class TransferStatus {
    PENDING_APPROVAL,
    READY_FOR_PEER,
    COMPLETED,
    REJECTED,
    FAILED
}

enum class NearbyPeerKind {
    MAC_AGENT,      // macOS running airbridge_mac.py (supports direct Android -> Mac push!)
    WEB_SESSION,    // iPhone / Mac browser currently open on AirBridge (zero-QR instant session)
    APPLE_MDNS      // iPhone / Mac discovered via Apple Bonjour on LAN (needs browser/agent open to receive)
}

data class NearbyPeer(
    val id: String,
    val name: String,
    val deviceModel: String,
    val ip: String,
    val port: Int,
    val kind: NearbyPeerKind,
    val token: String? = null,
    val isTrustedContact: Boolean = false,
    val contactId: String? = null,
    val lastSeenAt: Long = System.currentTimeMillis()
)

data class TrustedContact(
    val id: String,
    val name: String,
    val deviceModel: String,
    val token: String,
    val lastIp: String? = null,
    val peerPort: Int? = null,
    val peerKind: NearbyPeerKind = NearbyPeerKind.WEB_SESSION,
    val autoAccept: Boolean = true,
    val isDefaultTarget: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long = System.currentTimeMillis()
)

data class TransferItem(
    val id: String,
    val direction: TransferDirection,
    val kind: TransferKind,
    val contactId: String,
    val contactName: String,
    val peerModel: String = "Apple Device",
    val peerIp: String? = null,
    val peerPort: Int? = null,
    val peerKind: NearbyPeerKind = NearbyPeerKind.WEB_SESSION,
    val peerToken: String? = null,
    val isFromTrustedContact: Boolean = false,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val textContent: String? = null,
    val localPath: String? = null,
    val contentUri: String? = null,
    val status: TransferStatus = TransferStatus.COMPLETED,
    val createdAt: Long = System.currentTimeMillis(),
    val downloadedByPeer: Boolean = false
)

data class PairingSession(
    val code: String,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = System.currentTimeMillis() + 5 * 60 * 1000L
) {
    fun isExpired(now: Long = System.currentTimeMillis()): Boolean = now > expiresAt
}

data class AppSettings(
    val deviceName: String = Build.MODEL.ifBlank { "我的安卓手机" },
    val mdnsAlias: String = "airbridge",
    val port: Int = 8765,
    val autoSavePhotosToGallery: Boolean = true,
    val autoCopyIncomingText: Boolean = true,
    val remoteHost: String = "",
    val remotePort: Int = 8766,
    val remoteName: String = ""
) {
    val mdnsHost: String
        get() {
            val clean = mdnsAlias.lowercase()
                .replace(Regex("[^a-z0-9-]"), "-")
                .trim('-')
                .ifBlank { "airbridge" }
            return "$clean.local"
        }
}

data class IncomingApprovalRequest(
    val id: String,
    val contactName: String,
    val fileName: String,
    val sizeBytes: Long,
    val kind: TransferKind
)

data class PostTransferContactPrompt(
    val peerId: String,
    val peerName: String,
    val deviceModel: String,
    val token: String,
    val ip: String?,
    val port: Int?,
    val peerKind: NearbyPeerKind
)

data class ServerRuntimeState(
    val isRunning: Boolean = false,
    val mdnsActive: Boolean = false,
    val isScanningLan: Boolean = false,
    val isVpnActive: Boolean = false,
    val isWifiBypassActive: Boolean = false,
    val isHotspotActive: Boolean = false,
    val primaryIp: String? = null,
    val allIps: List<String> = emptyList(),
    val interfaceLabels: Map<String, String> = emptyMap(),
    val port: Int = 8765,
    val mdnsHost: String = "airbridge.local",
    val onlineContactIds: Set<String> = emptySet(),
    val lastError: String? = null
) {
    val mdnsUrl: String get() = "http://$mdnsHost:$port"
    val ipUrl: String? get() = primaryIp?.let { "http://$it:$port" }
    val bestReachableUrl: String get() = ipUrl ?: mdnsUrl
}
