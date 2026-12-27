import Foundation

enum MacTransferDirection: String, Codable {
    case incoming // Phone -> Mac
    case outgoing // Mac -> Phone
}

enum MacTransferKind: String, Codable {
    case file
    case text
}

enum MacPeerKind: String, Codable {
    case androidApp   // Android AirBridge app discovered via UDP 45876
    case webSession   // iPhone / Android browser connected to Mac's HTTP server
}

struct MacNearbyPeer: Identifiable, Equatable {
    let id: String
    var name: String
    var deviceModel: String
    var ip: String
    var port: Int
    var kind: MacPeerKind
    var token: String
    var isTrustedContact: Bool
    var lastSeenAt: Date
}

struct MacTrustedContact: Identifiable, Codable, Equatable {
    let id: String
    var name: String
    var deviceModel: String
    var token: String
    var lastIp: String?
    var peerPort: Int?
    var peerKind: MacPeerKind
    var autoAccept: Bool
    var isDefaultTarget: Bool
    var createdAt: Date
    var lastSeenAt: Date
}

struct MacTransferItem: Identifiable, Codable, Equatable {
    let id: String
    let direction: MacTransferDirection
    let kind: MacTransferKind
    var contactId: String
    var contactName: String
    var peerModel: String
    var peerIp: String?
    var peerPort: Int?
    var peerKind: MacPeerKind
    var peerToken: String?
    var isFromTrustedContact: Bool
    let fileName: String
    let mimeType: String
    let sizeBytes: Int64
    let textContent: String?
    let localPath: String?
    let createdAt: Date
    var downloadedByPeer: Bool
}

struct MacAppSettings: Codable, Equatable {
    var deviceName: String
    var port: Int
    var autoCopyText: Bool
    var autoOpenUrls: Bool
    var showNotifications: Bool

    static func defaultSettings() -> MacAppSettings {
        let host = Host.current().localizedName ?? ProcessInfo.processInfo.hostName
        let clean = host.replacingOccurrences(of: ".local", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
        return MacAppSettings(
            deviceName: clean.isEmpty ? "我的 Mac" : clean,
            port: 8766,
            autoCopyText: true,
            autoOpenUrls: true,
            showNotifications: true
        )
    }
}

struct MacPostTransferPrompt: Identifiable, Equatable {
    let id: String
    let peerId: String
    let peerName: String
    let deviceModel: String
    let token: String
    let ip: String?
    let port: Int?
    let peerKind: MacPeerKind
}

struct PersistedMacState: Codable {
    var settings: MacAppSettings
    var contacts: [MacTrustedContact]
    var transfers: [MacTransferItem]
}
