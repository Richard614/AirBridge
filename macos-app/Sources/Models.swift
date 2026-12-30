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
    var isShared: Bool
    let fileName: String
    let mimeType: String
    let sizeBytes: Int64
    let textContent: String?
    let localPath: String?
    let createdAt: Date
    var downloadedByPeer: Bool

    enum CodingKeys: String, CodingKey {
        case id, direction, kind, contactId, contactName, peerModel, peerIp, peerPort, peerKind, peerToken
        case isFromTrustedContact, isShared, fileName, mimeType, sizeBytes, textContent, localPath, createdAt, downloadedByPeer
    }

    init(
        id: String,
        direction: MacTransferDirection,
        kind: MacTransferKind,
        contactId: String,
        contactName: String,
        peerModel: String,
        peerIp: String?,
        peerPort: Int?,
        peerKind: MacPeerKind,
        peerToken: String?,
        isFromTrustedContact: Bool,
        isShared: Bool = true,
        fileName: String,
        mimeType: String,
        sizeBytes: Int64,
        textContent: String?,
        localPath: String?,
        createdAt: Date,
        downloadedByPeer: Bool
    ) {
        self.id = id
        self.direction = direction
        self.kind = kind
        self.contactId = contactId
        self.contactName = contactName
        self.peerModel = peerModel
        self.peerIp = peerIp
        self.peerPort = peerPort
        self.peerKind = peerKind
        self.peerToken = peerToken
        self.isFromTrustedContact = isFromTrustedContact
        self.isShared = isShared
        self.fileName = fileName
        self.mimeType = mimeType
        self.sizeBytes = sizeBytes
        self.textContent = textContent
        self.localPath = localPath
        self.createdAt = createdAt
        self.downloadedByPeer = downloadedByPeer
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        direction = try c.decode(MacTransferDirection.self, forKey: .direction)
        kind = try c.decode(MacTransferKind.self, forKey: .kind)
        contactId = try c.decode(String.self, forKey: .contactId)
        contactName = try c.decode(String.self, forKey: .contactName)
        peerModel = try c.decodeIfPresent(String.self, forKey: .peerModel) ?? "Mobile"
        peerIp = try c.decodeIfPresent(String.self, forKey: .peerIp)
        peerPort = try c.decodeIfPresent(Int.self, forKey: .peerPort)
        peerKind = try c.decodeIfPresent(MacPeerKind.self, forKey: .peerKind) ?? .webSession
        peerToken = try c.decodeIfPresent(String.self, forKey: .peerToken)
        isFromTrustedContact = try c.decodeIfPresent(Bool.self, forKey: .isFromTrustedContact) ?? false
        isShared = try c.decodeIfPresent(Bool.self, forKey: .isShared) ?? true
        fileName = try c.decode(String.self, forKey: .fileName)
        mimeType = try c.decode(String.self, forKey: .mimeType)
        sizeBytes = try c.decode(Int64.self, forKey: .sizeBytes)
        textContent = try c.decodeIfPresent(String.self, forKey: .textContent)
        localPath = try c.decodeIfPresent(String.self, forKey: .localPath)
        createdAt = try c.decode(Date.self, forKey: .createdAt)
        downloadedByPeer = try c.decodeIfPresent(Bool.self, forKey: .downloadedByPeer) ?? false
    }
}

struct MacAppSettings: Codable, Equatable {
    var deviceName: String
    var port: Int
    var autoCopyText: Bool
    var autoOpenUrls: Bool
    var showNotifications: Bool
    var remoteControlEnabled: Bool
    var remotePin: String
    var keepMacAwake: Bool
    var customTunnelToken: String

    enum CodingKeys: String, CodingKey {
        case deviceName, port, autoCopyText, autoOpenUrls, showNotifications
        case remoteControlEnabled, remotePin, keepMacAwake, customTunnelToken
    }

    init(
        deviceName: String,
        port: Int,
        autoCopyText: Bool,
        autoOpenUrls: Bool,
        showNotifications: Bool,
        remoteControlEnabled: Bool = true,
        remotePin: String = MacAppSettings.generatePin(),
        keepMacAwake: Bool = false,
        customTunnelToken: String = ""
    ) {
        self.deviceName = deviceName
        self.port = port
        self.autoCopyText = autoCopyText
        self.autoOpenUrls = autoOpenUrls
        self.showNotifications = showNotifications
        self.remoteControlEnabled = remoteControlEnabled
        self.remotePin = remotePin
        self.keepMacAwake = keepMacAwake
        self.customTunnelToken = customTunnelToken
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let def = MacAppSettings.defaultSettings()
        deviceName = try c.decodeIfPresent(String.self, forKey: .deviceName) ?? def.deviceName
        port = try c.decodeIfPresent(Int.self, forKey: .port) ?? def.port
        autoCopyText = try c.decodeIfPresent(Bool.self, forKey: .autoCopyText) ?? true
        autoOpenUrls = try c.decodeIfPresent(Bool.self, forKey: .autoOpenUrls) ?? true
        showNotifications = try c.decodeIfPresent(Bool.self, forKey: .showNotifications) ?? true
        remoteControlEnabled = try c.decodeIfPresent(Bool.self, forKey: .remoteControlEnabled) ?? true
        let savedPin = try c.decodeIfPresent(String.self, forKey: .remotePin) ?? ""
        remotePin = savedPin.count >= 4 ? savedPin : MacAppSettings.generatePin()
        keepMacAwake = try c.decodeIfPresent(Bool.self, forKey: .keepMacAwake) ?? false
        customTunnelToken = try c.decodeIfPresent(String.self, forKey: .customTunnelToken) ?? ""
    }

    static func generatePin() -> String {
        var bytes = [UInt8](repeating: 0, count: 4)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let num = (UInt32(bytes[0]) << 24) | (UInt32(bytes[1]) << 16) | (UInt32(bytes[2]) << 8) | UInt32(bytes[3])
        return String(format: "%06d", num % 1_000_000)
    }

    static func defaultSettings() -> MacAppSettings {
        let host = Host.current().localizedName ?? ProcessInfo.processInfo.hostName
        let clean = host.replacingOccurrences(of: ".local", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
        return MacAppSettings(
            deviceName: clean.isEmpty ? "我的 Mac" : clean,
            port: 8766,
            autoCopyText: true,
            autoOpenUrls: true,
            showNotifications: true,
            remoteControlEnabled: true,
            remotePin: generatePin(),
            keepMacAwake: false,
            customTunnelToken: ""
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
