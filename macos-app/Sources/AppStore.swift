import Foundation
import AppKit

final class AppStore: ObservableObject {
    static let shared = AppStore()

    @Published var settings: MacAppSettings = .defaultSettings()
    @Published var contacts: [MacTrustedContact] = []
    @Published var nearbyPeers: [MacNearbyPeer] = []
    @Published var transfers: [MacTransferItem] = []
    @Published var stagedFileUrls: [URL] = []
    @Published var stagedText: String = ""

    @Published var isServerRunning: Bool = false
    @Published var primaryIp: String? = nil
    @Published var tailscaleIp: String? = nil
    @Published var globalIpv6: String? = nil
    @Published var bonjourHost: String = ""
    @Published var onlinePeerIds: Set<String> = []
    @Published var statusBanner: String = "正在启动局域网隔空服务..."
    @Published var postTransferPrompt: MacPostTransferPrompt? = nil

    let downloadsDir: URL
    let outboxDir: URL
    private let stateFileUrl: URL
    private let queue = DispatchQueue(label: "com.airbridge.mac.store", qos: .userInitiated)
    private var guestSessionsByToken: [String: MacNearbyPeer] = [:]
    private var androidTokensByIp: [String: String] = [:]
    private var sseCallbacks: [UUID: (String, String) -> Void] = [:]
    private var remoteSessionTokens: Set<String> = []
    private var pinAttemptsByIp: [String: (count: Int, lockUntil: Date?)] = [:]
    private var globalPinFailures: Int = 0
    private var globalPinLockUntil: Date? = nil

    var remoteLanUrl: String {
        "\(bestUrl)/remote"
    }

    var tailscaleHubUrl: String? {
        guard let ip = tailscaleIp, !ip.isEmpty else { return nil }
        return "http://\(ip):\(settings.port)"
    }

    var tailscaleRemoteUrl: String? {
        guard let base = tailscaleHubUrl else { return nil }
        return "\(base)/remote"
    }

    var ipv6HubUrl: String? {
        guard let ip6 = globalIpv6, !ip6.isEmpty else { return nil }
        return "http://[\(ip6)]:\(settings.port)"
    }

    var ipv6RemoteUrl: String? {
        guard let base = ipv6HubUrl else { return nil }
        return "\(base)/remote"
    }

    var bestUrl: String {
        if let ip = primaryIp {
            return "http://\(ip):\(settings.port)"
        }
        return "http://127.0.0.1:\(settings.port)"
    }

    var bonjourUrl: String? {
        guard !bonjourHost.isEmpty else { return nil }
        return "http://\(bonjourHost):\(settings.port)"
    }

    private init() {
        let fm = FileManager.default
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            .appendingPathComponent("AirBridge", isDirectory: true)
        try? fm.createDirectory(at: appSupport, withIntermediateDirectories: true)

        self.stateFileUrl = appSupport.appendingPathComponent("state.json")
        self.outboxDir = appSupport.appendingPathComponent("outbox", isDirectory: true)
        // Clean up any legacy cached duplicates from earlier versions so zero junk remains on disk
        if let legacyFiles = try? fm.contentsOfDirectory(at: outboxDir, includingPropertiesForKeys: nil) {
            for f in legacyFiles { try? fm.removeItem(at: f) }
        }

        let dl = fm.urls(for: .downloadsDirectory, in: .userDomainMask).first!
            .appendingPathComponent("AirBridge", isDirectory: true)
        try? fm.createDirectory(at: dl, withIntermediateDirectories: true)
        self.downloadsDir = dl

        let rawHost = ProcessInfo.processInfo.hostName
        self.bonjourHost = rawHost.hasSuffix(".local") ? rawHost : "\(rawHost).local"

        loadFromDisk()
        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: stateFileUrl.path)
        if settings.keepMacAwake {
            RemoteControlEngine.shared.setKeepAwake(true)
        }
    }

    // MARK: - Remote Control PIN & Session Security

    private static func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let ab = Array(a.utf8)
        let bb = Array(b.utf8)
        var diff: UInt8 = ab.count == bb.count ? 0 : 1
        let maxLen = max(ab.count, bb.count)
        for i in 0..<maxLen {
            let x = i < ab.count ? ab[i] : 0
            let y = i < bb.count ? bb[i] : 0
            diff |= (x ^ y)
        }
        return diff == 0
    }

    func verifyRemotePin(_ inputPin: String, clientIp: String) -> (token: String?, error: String?) {
        queue.sync {
            let now = Date()
            if let gUntil = globalPinLockUntil, gUntil > now {
                let secs = Int(gUntil.timeIntervalSince(now).rounded(.up))
                return (nil, "全局安全锁定中，请 \(secs) 秒后再试")
            }
            if let rec = pinAttemptsByIp[clientIp], let until = rec.lockUntil, until > now {
                let secs = Int(until.timeIntervalSince(now).rounded(.up))
                return (nil, "错误次数过多，请 \(secs) 秒后再试")
            }
            let expected = settings.remotePin.trimmingCharacters(in: .whitespacesAndNewlines)
            let actual = inputPin.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !expected.isEmpty, Self.constantTimeEquals(actual, expected) else {
                globalPinFailures += 1
                if globalPinFailures >= 15 {
                    globalPinLockUntil = now.addingTimeInterval(300)
                    globalPinFailures = 0
                    return (nil, "累计错误次数过多，已触发 5 分钟全局安全锁定")
                }
                var rec = pinAttemptsByIp[clientIp] ?? (0, nil)
                rec.count += 1
                if rec.count >= 5 {
                    rec.lockUntil = now.addingTimeInterval(60)
                    rec.count = 0
                    pinAttemptsByIp[clientIp] = rec
                    return (nil, "PIN 码错误 5 次，已安全锁定 60 秒")
                }
                pinAttemptsByIp[clientIp] = rec
                return (nil, "PIN 码不正确（还可尝试 \(5 - rec.count) 次）")
            }
            pinAttemptsByIp.removeValue(forKey: clientIp)
            globalPinFailures = 0
            globalPinLockUntil = nil
            let tok = Self.randomToken()
            remoteSessionTokens.insert(tok)
            return (tok, nil)
        }
    }

    func isValidRemoteToken(_ token: String?) -> Bool {
        guard let t = token, !t.isEmpty else { return false }
        return queue.sync { remoteSessionTokens.contains(t) }
    }

    func revokeRemoteToken(_ token: String?) {
        guard let t = token, !t.isEmpty else { return }
        queue.sync { _ = remoteSessionTokens.remove(t) }
    }

    func revokeAllRemoteSessions() {
        queue.sync { remoteSessionTokens.removeAll() }
    }

    func regenerateRemotePin() {
        let fresh = MacAppSettings.generatePin()
        revokeAllRemoteSessions()
        DispatchQueue.main.async {
            self.settings.remotePin = fresh
            self.saveToDiskLocked()
        }
    }

    func updateRemotePin(_ newPin: String) -> Bool {
        let clean = newPin.trimmingCharacters(in: .whitespacesAndNewlines)
        guard clean.count >= 4 && clean.count <= 16 else { return false }
        revokeAllRemoteSessions()
        DispatchQueue.main.async {
            self.settings.remotePin = clean
            self.saveToDiskLocked()
        }
        return true
    }

    // MARK: - Android Push Token Cache

    func getAndroidToken(for ip: String) -> String? {
        queue.sync { androidTokensByIp[ip] }
    }

    func setAndroidToken(_ token: String, for ip: String) {
        queue.sync { androidTokensByIp[ip] = token }
    }

    // MARK: - SSE Event Bus

    func addSseListener(_ listener: @escaping (String, String) -> Void) -> UUID {
        let id = UUID()
        queue.sync { sseCallbacks[id] = listener }
        return id
    }

    func removeSseListener(_ id: UUID) {
        queue.sync { _ = sseCallbacks.removeValue(forKey: id) }
    }

    func emitSse(targetPeerId: String, jsonPayload: String) {
        let listeners: [(String, String) -> Void] = queue.sync { Array(sseCallbacks.values) }
        for fn in listeners {
            fn(targetPeerId, jsonPayload)
        }
    }

    func markOnline(_ peerId: String, online: Bool) {
        DispatchQueue.main.async {
            if online {
                self.onlinePeerIds.insert(peerId)
            } else {
                self.onlinePeerIds.remove(peerId)
            }
        }
    }

    // MARK: - Peers & Contacts

    func registerOrRefreshWebGuest(
        existingToken: String?,
        deviceName: String,
        deviceModel: String,
        remoteIp: String
    ) -> (id: String, name: String, model: String, token: String, isTrusted: Bool, autoAccept: Bool) {
        var result: (String, String, String, String, Bool, Bool)!
        queue.sync {
            if let tok = existingToken, let idx = contacts.firstIndex(where: { $0.token == tok }) {
                var c = contacts[idx]
                c.lastIp = remoteIp
                c.lastSeenAt = Date()
                let updated = c
                DispatchQueue.main.async {
                    if let i = self.contacts.firstIndex(where: { $0.id == updated.id }) {
                        self.contacts[i] = updated
                    }
                    self.saveToDiskLocked()
                }
                upsertNearbyPeer(MacNearbyPeer(
                    id: updated.id,
                    name: updated.name,
                    deviceModel: updated.deviceModel,
                    ip: remoteIp,
                    port: 0,
                    kind: .webSession,
                    token: updated.token,
                    isTrustedContact: true,
                    lastSeenAt: Date()
                ))
                result = (updated.id, updated.name, updated.deviceModel, updated.token, true, updated.autoAccept)
                return
            }

            let cleanName = deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
            let finalName = cleanName.isEmpty ? "附近设备" : cleanName
            let cleanModel = deviceModel.trimmingCharacters(in: .whitespacesAndNewlines)
            let finalModel = cleanModel.isEmpty ? "iPhone / 手机" : cleanModel

            if let tok = existingToken, var guest = guestSessionsByToken[tok] {
                guest.name = finalName
                guest.deviceModel = finalModel
                guest.ip = remoteIp
                guest.lastSeenAt = Date()
                guestSessionsByToken[tok] = guest
                upsertNearbyPeer(guest)
                result = (guest.id, guest.name, guest.deviceModel, guest.token, false, true)
                return
            }

            let newToken = Self.randomToken()
            let guestId = "guest_\(UUID().uuidString.prefix(8))"
            let guest = MacNearbyPeer(
                id: guestId,
                name: finalName,
                deviceModel: finalModel,
                ip: remoteIp,
                port: 0,
                kind: .webSession,
                token: newToken,
                isTrustedContact: false,
                lastSeenAt: Date()
            )
            guestSessionsByToken[newToken] = guest
            upsertNearbyPeer(guest)
            result = (guest.id, guest.name, guest.deviceModel, guest.token, false, true)
        }
        return result
    }

    func resolveToken(_ token: String?) -> (id: String, name: String, model: String, token: String, ip: String?, isTrusted: Bool)? {
        guard let tok = token, !tok.isEmpty else { return nil }
        return queue.sync {
            if let c = contacts.first(where: { $0.token == tok }) {
                return (c.id, c.name, c.deviceModel, c.token, c.lastIp, true)
            }
            if let g = guestSessionsByToken[tok] {
                return (g.id, g.name, g.deviceModel, g.token, g.ip, false)
            }
            return nil
        }
    }

    func upsertNearbyPeer(_ peer: MacNearbyPeer) {
        DispatchQueue.main.async {
            let matchedContact = self.contacts.first {
                $0.id == peer.id || $0.token == peer.token || ($0.lastIp == peer.ip && $0.peerKind == peer.kind)
            }
            var adjusted = peer
            if let c = matchedContact {
                adjusted.isTrustedContact = true
                adjusted.name = c.name
            }
            if let idx = self.nearbyPeers.firstIndex(where: { $0.id == adjusted.id || ($0.ip == adjusted.ip && $0.kind == adjusted.kind) }) {
                self.nearbyPeers[idx] = adjusted
            } else {
                self.nearbyPeers.insert(adjusted, at: 0)
            }
        }
    }

    func pruneStalePeers(olderThan seconds: TimeInterval = 45) {
        let cutoff = Date().addingTimeInterval(-seconds)
        DispatchQueue.main.async {
            // Only mutate @Published nearbyPeers if a peer is actually stale so SwiftUI never redraws needlessly every 5s!
            let hasStale = self.nearbyPeers.contains { peer in
                peer.lastSeenAt < cutoff && !self.onlinePeerIds.contains(peer.id)
            }
            if hasStale {
                self.nearbyPeers.removeAll { peer in
                    peer.lastSeenAt < cutoff && !self.onlinePeerIds.contains(peer.id)
                }
            }
        }
    }

    func promoteToContact(
        peerId: String,
        name: String,
        deviceModel: String,
        token: String?,
        ip: String?,
        port: Int?,
        peerKind: MacPeerKind
    ) {
        let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let finalName = cleanName.isEmpty ? "我的手机" : cleanName
        let finalToken = (token?.isEmpty == false) ? token! : Self.randomToken()
        let now = Date()

        DispatchQueue.main.async {
            if let idx = self.contacts.firstIndex(where: { $0.id == peerId || $0.token == finalToken }) {
                self.contacts[idx].name = finalName
                self.contacts[idx].lastIp = ip ?? self.contacts[idx].lastIp
                self.contacts[idx].peerPort = port ?? self.contacts[idx].peerPort
                self.contacts[idx].peerKind = peerKind
                self.contacts[idx].lastSeenAt = now
            } else {
                let contact = MacTrustedContact(
                    id: peerId.isEmpty ? UUID().uuidString : peerId,
                    name: finalName,
                    deviceModel: deviceModel,
                    token: finalToken,
                    lastIp: ip,
                    peerPort: port,
                    peerKind: peerKind,
                    autoAccept: true,
                    isDefaultTarget: self.contacts.isEmpty,
                    createdAt: now,
                    lastSeenAt: now
                )
                self.contacts.append(contact)
            }

            for i in self.transfers.indices {
                if self.transfers[i].contactId == peerId || self.transfers[i].peerToken == finalToken {
                    self.transfers[i].contactName = finalName
                    self.transfers[i].isFromTrustedContact = true
                }
            }
            for i in self.nearbyPeers.indices {
                if self.nearbyPeers[i].id == peerId || self.nearbyPeers[i].token == finalToken {
                    self.nearbyPeers[i].isTrustedContact = true
                    self.nearbyPeers[i].name = finalName
                }
            }
            self.postTransferPrompt = nil
            self.saveToDiskLocked()

            let payload = "{\"type\":\"promoted\",\"contactName\":\"\(Self.escapeJson(finalName))\",\"autoAccept\":true}"
            self.emitSse(targetPeerId: peerId, jsonPayload: payload)
        }
    }

    func removeContact(_ id: String) {
        DispatchQueue.main.async {
            self.contacts.removeAll { $0.id == id }
            for i in self.nearbyPeers.indices where self.nearbyPeers[i].id == id {
                self.nearbyPeers[i].isTrustedContact = false
            }
            self.saveToDiskLocked()
        }
    }

    func offerAddContactIfNeeded(
        peerId: String,
        peerName: String,
        deviceModel: String,
        token: String,
        ip: String?,
        port: Int?,
        peerKind: MacPeerKind
    ) {
        DispatchQueue.main.async {
            let exists = self.contacts.contains {
                $0.id == peerId || $0.token == token || (ip != nil && $0.lastIp == ip && $0.name == peerName)
            }
            if !exists {
                self.postTransferPrompt = MacPostTransferPrompt(
                    id: UUID().uuidString,
                    peerId: peerId,
                    peerName: peerName,
                    deviceModel: deviceModel,
                    token: token,
                    ip: ip,
                    port: port,
                    peerKind: peerKind
                )
            }
        }
    }

    // MARK: - Transfers (Zero Race Condition + 3-Way Shared Hub!)

    func recordTransfer(_ item: MacTransferItem, broadcastToAllWeb: Bool = true) {
        let updateBlock = {
            self.transfers.insert(item, at: 0)
            if self.transfers.count > 200 {
                self.transfers = Array(self.transfers.prefix(200))
            }
            self.saveToDiskLocked()
            // Emit SSE AFTER transfers array is already updated so /api/status immediately sees it!
            let json = Self.transferToJsonString(item)
            let target = broadcastToAllWeb ? "*" : item.contactId
            self.emitSse(targetPeerId: target, jsonPayload: "{\"type\":\"new_item\",\"item\":\(json)}")
        }
        if Thread.isMainThread {
            updateBlock()
        } else {
            DispatchQueue.main.async(execute: updateBlock)
        }
    }

    func queueOutgoingFile(to targetId: String, targetName: String, isTrusted: Bool, fileUrl: URL) -> Result<MacTransferItem, Error> {
        let needsScope = fileUrl.startAccessingSecurityScopedResource()
        defer { if needsScope { fileUrl.stopAccessingSecurityScopedResource() } }

        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: fileUrl.path, isDirectory: &isDir) else {
            return .failure(NSError(domain: "AirBridge", code: 1, userInfo: [NSLocalizedDescriptionKey: "找不到文件：\(fileUrl.lastPathComponent)"]))
        }
        if isDir.boolValue {
            return .failure(NSError(domain: "AirBridge", code: 2, userInfo: [NSLocalizedDescriptionKey: "暂不支持直接拖整个文件夹，请先压缩成 zip 或选中里面的文件"]))
        }

        // Zero-copy! Reference the original file path directly in read-only mode — 0 extra disk usage!
        let itemId = UUID().uuidString
        let fileName = fileUrl.lastPathComponent
        let size = (try? FileManager.default.attributesOfItem(atPath: fileUrl.path)[.size] as? Int64) ?? 0
        let item = MacTransferItem(
            id: itemId,
            direction: .outgoing,
            kind: .file,
            contactId: targetId,
            contactName: targetName,
            peerModel: "Shared Hub",
            peerIp: nil,
            peerPort: nil,
            peerKind: .webSession,
            peerToken: nil,
            isFromTrustedContact: isTrusted,
            isShared: true,
            fileName: fileName,
            mimeType: Self.guessMime(fileName),
            sizeBytes: size,
            textContent: nil,
            localPath: fileUrl.path,
            createdAt: Date(),
            downloadedByPeer: false
        )
        recordTransfer(item, broadcastToAllWeb: true)
        return .success(item)
    }

    func queueOutgoingText(to targetId: String, targetName: String, isTrusted: Bool, text: String) -> MacTransferItem {
        let item = MacTransferItem(
            id: UUID().uuidString,
            direction: .outgoing,
            kind: .text,
            contactId: targetId,
            contactName: targetName,
            peerModel: "Shared Hub",
            peerIp: nil,
            peerPort: nil,
            peerKind: .webSession,
            peerToken: nil,
            isFromTrustedContact: isTrusted,
            isShared: true,
            fileName: "文本消息",
            mimeType: "text/plain",
            sizeBytes: Int64(text.utf8.count),
            textContent: text,
            localPath: nil,
            createdAt: Date(),
            downloadedByPeer: false
        )
        recordTransfer(item, broadcastToAllWeb: true)
        return item
    }

    func forwardItemToAllPhones(_ item: MacTransferItem) {
        let forwarded = MacTransferItem(
            id: UUID().uuidString,
            direction: .outgoing,
            kind: item.kind,
            contactId: "*",
            contactName: "所有手机",
            peerModel: "Shared Hub",
            peerIp: nil,
            peerPort: nil,
            peerKind: .webSession,
            peerToken: nil,
            isFromTrustedContact: true,
            isShared: true,
            fileName: item.fileName,
            mimeType: item.mimeType,
            sizeBytes: item.sizeBytes,
            textContent: item.textContent,
            localPath: item.localPath,
            createdAt: Date(),
            downloadedByPeer: false
        )
        recordTransfer(forwarded, broadcastToAllWeb: true)
    }

    func markDownloaded(itemId: String, peerId: String) {
        DispatchQueue.main.async {
            if let idx = self.transfers.firstIndex(where: { $0.id == itemId }) {
                self.transfers[idx].downloadedByPeer = true
                self.saveToDiskLocked()
            }
        }
    }

    func deleteTransfer(_ id: String) {
        DispatchQueue.main.async {
            // Never delete user's original files; only remove legacy outbox copies if any exist
            if let item = self.transfers.first(where: { $0.id == id }),
               item.direction == .outgoing,
               let path = item.localPath,
               path.hasPrefix(self.outboxDir.path) {
                try? FileManager.default.removeItem(atPath: path)
            }
            self.transfers.removeAll { $0.id == id }
            self.saveToDiskLocked()
        }
    }

    /// Returns items visible to a connected phone in the 3-way LAN hub:
    /// - All files/texts sent from Mac (to this phone or shared pool)
    /// - All files/texts uploaded by OTHER phones (so S25 <-> iPhone transfer seamlessly via Mac!)
    func hubItemsForPeer(_ peerId: String) -> [MacTransferItem] {
        let all: [MacTransferItem] = Thread.isMainThread ? transfers : DispatchQueue.main.sync { self.transfers }
        return all.filter { item in
            item.isShared || item.contactId == peerId || item.contactId == "*"
        }
    }

    func transferById(_ id: String) -> MacTransferItem? {
        if Thread.isMainThread {
            return transfers.first { $0.id == id }
        }
        return DispatchQueue.main.sync {
            self.transfers.first { $0.id == id }
        }
    }

    // MARK: - Persistence

    func saveSettings(_ updated: MacAppSettings) {
        DispatchQueue.main.async {
            self.settings = updated
            self.saveToDiskLocked()
        }
    }

    private func saveToDiskLocked() {
        let state = PersistedMacState(settings: settings, contacts: contacts, transfers: transfers)
        if let data = try? JSONEncoder().encode(state) {
            try? data.write(to: stateFileUrl, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: stateFileUrl.path)
        }
    }

    private func loadFromDisk() {
        guard let data = try? Data(contentsOf: stateFileUrl),
              let state = try? JSONDecoder().decode(PersistedMacState.self, from: data) else {
            return
        }
        self.settings = state.settings
        self.contacts = state.contacts
        self.transfers = state.transfers
    }

    // MARK: - Helpers

    static func randomToken() -> String {
        var bytes = [UInt8](repeating: 0, count: 24)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        return Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func guessMime(_ name: String) -> String {
        switch (name as NSString).pathExtension.lowercased() {
        case "jpg", "jpeg": return "image/jpeg"
        case "png": return "image/png"
        case "heic": return "image/heic"
        case "gif": return "image/gif"
        case "webp": return "image/webp"
        case "mp4", "m4v": return "video/mp4"
        case "mov": return "video/quicktime"
        case "pdf": return "application/pdf"
        case "zip": return "application/zip"
        case "txt": return "text/plain"
        default: return "application/octet-stream"
        }
    }

    static func formatBytes(_ bytes: Int64) -> String {
        if bytes < 1024 { return "\(bytes) B" }
        let kb = Double(bytes) / 1024.0
        if kb < 1024 { return String(format: "%.1f KB", kb) }
        let mb = kb / 1024.0
        if mb < 1024 { return String(format: "%.1f MB", mb) }
        return String(format: "%.2f GB", mb / 1024.0)
    }

    static func escapeJson(_ s: String) -> String {
        s.replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "\"", with: "\\\"")
            .replacingOccurrences(of: "\n", with: "\\n")
            .replacingOccurrences(of: "\r", with: "\\r")
            .replacingOccurrences(of: "\t", with: "\\t")
    }

    static func transferToJsonString(_ t: MacTransferItem) -> String {
        let dir = t.direction == .incoming ? "INCOMING" : "OUTGOING"
        let kind = t.kind == .file ? "FILE" : "TEXT"
        let textField = t.textContent.map { "\"\(escapeJson($0))\"" } ?? "null"
        let ms = Int64(t.createdAt.timeIntervalSince1970 * 1000)
        return """
        {"id":"\(escapeJson(t.id))","direction":"\(dir)","kind":"\(kind)","contactId":"\(escapeJson(t.contactId))","contactName":"\(escapeJson(t.contactName))","fileName":"\(escapeJson(t.fileName))","mimeType":"\(escapeJson(t.mimeType))","sizeBytes":\(t.sizeBytes),"textContent":\(textField),"status":"COMPLETED","createdAt":\(ms),"downloadedByPeer":\(t.downloadedByPeer ? "true" : "false")}
        """
    }
}
