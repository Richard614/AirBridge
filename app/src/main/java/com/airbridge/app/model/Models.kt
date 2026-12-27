package com.airbridge.app.model

import android.os.Build

enum class TransferDirection {
    INCOMING, // iPhone -> Android
    OUTGOING  // Android -> iPhone
}

enum class TransferKind {
    FILE,
    TEXT
}

enum class TransferStatus {
    PENDING_APPROVAL,
    READY_FOR_IPHONE,
    COMPLETED,
    REJECTED,
    FAILED
}

data class TrustedContact(
    val id: String,
    val name: String,
    val deviceModel: String,
    val token: String,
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
    val autoCopyIncomingText: Boolean = true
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

data class ServerRuntimeState(
    val isRunning: Boolean = false,
    val mdnsActive: Boolean = false,
    val primaryIp: String? = null,
    val allIps: List<String> = emptyList(),
    val port: Int = 8765,
    val mdnsHost: String = "airbridge.local",
    val onlineContactIds: Set<String> = emptySet(),
    val lastError: String? = null
) {
    val mdnsUrl: String get() = "http://$mdnsHost:$port"
    val ipUrl: String? get() = primaryIp?.let { "http://$it:$port" }
}
