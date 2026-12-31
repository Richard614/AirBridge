import Foundation
import AppKit
import Darwin

final class NetworkEngine: NSObject {
    static let shared = NetworkEngine()

    private let store = AppStore.shared
    private let httpQueue = DispatchQueue(label: "com.airbridge.mac.http", attributes: .concurrent)
    private let udpQueue = DispatchQueue(label: "com.airbridge.mac.udp", qos: .utility)

    private var serverFd: Int32 = -1
    private var udpFd: Int32 = -1
    private var running = false
    private var bonjourService: NetService?
    private var ipTimer: DispatchSourceTimer?

    private static let udpPort: UInt16 = 45876

    func start() {
        stop()
        running = true
        refreshIp()

        let port = UInt16(store.settings.port)
        startHttpServer(port: port)
        startUdpDiscovery(httpPort: Int(port))
        startBonjour(port: Int32(port))
        startIpWatcher()
    }

    func stop() {
        running = false
        RemoteControlEngine.shared.stopCaptureStream()
        RemoteControlEngine.shared.setKeepAwake(false)
        RemoteTunnelManager.shared.stop()
        ipTimer?.cancel()
        ipTimer = nil

        bonjourService?.stop()
        bonjourService = nil

        if serverFd >= 0 {
            Darwin.shutdown(serverFd, SHUT_RDWR)
            Darwin.close(serverFd)
            serverFd = -1
        }
        if udpFd >= 0 {
            Darwin.close(udpFd)
            udpFd = -1
        }
        DispatchQueue.main.async {
            self.store.isServerRunning = false
            self.store.statusBanner = "服务已暂停"
        }
    }

    func refreshIp() {
        let ip = Self.detectPrimaryLanIp()
        let tsIp = Self.detectTailscaleIp()
        let ip6 = Self.detectGlobalIpv6()
        DispatchQueue.main.async {
            if self.store.primaryIp != ip { self.store.primaryIp = ip }
            if self.store.tailscaleIp != tsIp { self.store.tailscaleIp = tsIp }
            if self.store.globalIpv6 != ip6 { self.store.globalIpv6 = ip6 }
            if self.running {
                let newBanner: String
                if let ip = ip {
                    newBanner = "在线 · http://\(ip):\(self.store.settings.port)"
                } else if let ts = tsIp {
                    newBanner = "Tailscale 5G 在线 · http://\(ts):\(self.store.settings.port)"
                } else if let ip6 = ip6 {
                    newBanner = "IPv6 在线 · http://[\(ip6)]:\(self.store.settings.port)"
                } else {
                    newBanner = "未检测到局域网 IP，请检查 Wi-Fi / 有线网络"
                }
                if self.store.statusBanner != newBanner {
                    self.store.statusBanner = newBanner
                }
            }
        }
    }

    func broadcastNow() {
        udpQueue.async {
            self.sendUdpAnnouncement(to: "255.255.255.255")
            if let ip = Self.detectPrimaryLanIp() {
                let parts = ip.split(separator: ".")
                if parts.count == 4 {
                    self.sendUdpAnnouncement(to: "\(parts[0]).\(parts[1]).\(parts[2]).255")
                }
            }
        }
    }

    // MARK: - Bonjour

    private func startBonjour(port: Int32) {
        DispatchQueue.main.async {
            let svc = NetService(domain: "local.", type: "_airbridge._tcp.", name: self.store.settings.deviceName, port: port)
            svc.publish()
            self.bonjourService = svc
        }
    }

    private func startIpWatcher() {
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        timer.schedule(deadline: .now() + 4, repeating: 5)
        timer.setEventHandler { [weak self] in
            guard let self = self, self.running else { return }
            self.refreshIp()
            self.store.pruneStalePeers()
        }
        timer.resume()
        ipTimer = timer
    }

    // MARK: - UDP Discovery (Port 45876)

    private func startUdpDiscovery(httpPort: Int) {
        udpQueue.async { [weak self] in
            guard let self = self else { return }
            let fd = Darwin.socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
            guard fd >= 0 else { return }
            self.udpFd = fd

            var yes: Int32 = 1
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
            setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, &yes, socklen_t(MemoryLayout<Int32>.size))
            setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &yes, socklen_t(MemoryLayout<Int32>.size))

            var tv = timeval(tv_sec: 1, tv_usec: 0)
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

            var addr = sockaddr_in()
            addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
            addr.sin_family = sa_family_t(AF_INET)
            addr.sin_port = Self.udpPort.bigEndian
            addr.sin_addr = in_addr(s_addr: INADDR_ANY)

            let bindOk = withUnsafePointer(to: &addr) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
            if bindOk != 0 {
                // Fallback to ephemeral port if 45876 already taken
                addr.sin_port = 0
                _ = withUnsafePointer(to: &addr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                    }
                }
            }

            var lastBroadcast = Date.distantPast
            var buf = [UInt8](repeating: 0, count: 2048)

            while self.running && self.udpFd >= 0 {
                if Date().timeIntervalSince(lastBroadcast) >= 4.0 {
                    self.sendUdpAnnouncement(to: "255.255.255.255")
                    if let ip = Self.detectPrimaryLanIp() {
                        let parts = ip.split(separator: ".")
                        if parts.count == 4 {
                            self.sendUdpAnnouncement(to: "\(parts[0]).\(parts[1]).\(parts[2]).255")
                        }
                    }
                    lastBroadcast = Date()
                }

                var srcAddr = sockaddr_in()
                var srcLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let n = withUnsafeMutablePointer(to: &srcAddr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.recvfrom(fd, &buf, buf.count, 0, $0, &srcLen)
                    }
                }
                if n > 0 {
                    let data = Data(bytes: buf, count: n)
                    var ipBuf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                    var inAddr = srcAddr.sin_addr
                    inet_ntop(AF_INET, &inAddr, &ipBuf, socklen_t(INET_ADDRSTRLEN))
                    let senderIp = String(cString: ipBuf)
                    self.handleUdpMessage(data, senderIp: senderIp)
                }
            }
        }
    }

    private func sendUdpAnnouncement(to targetIp: String) {
        let fd = udpFd
        guard fd >= 0 else { return }
        let name = store.settings.deviceName
        let port = store.settings.port
        let agentId = "mac_\(ProcessInfo.processInfo.hostName.replacingOccurrences(of: ".local", with: ""))"
        let json = """
        {"type":"airbridge_agent","id":"\(AppStore.escapeJson(agentId))","name":"\(AppStore.escapeJson(name))","model":"macOS · 灵犀接收端","port":\(port)}
        """
        let bytes = Array(json.utf8)

        var dest = sockaddr_in()
        dest.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        dest.sin_family = sa_family_t(AF_INET)
        dest.sin_port = Self.udpPort.bigEndian
        inet_pton(AF_INET, targetIp, &dest.sin_addr)

        _ = bytes.withUnsafeBytes { ptr in
            withUnsafePointer(to: &dest) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.sendto(fd, ptr.baseAddress, bytes.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
    }

    private func handleUdpMessage(_ data: Data, senderIp: String) {
        if let myIp = Self.detectPrimaryLanIp(), senderIp == myIp { return }
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = obj["type"] as? String else { return }

        if type == "airbridge_hello" {
            // Reply immediately unicast so Android discovers this Mac in <50ms!
            sendUdpAnnouncement(to: senderIp)

            let name = (obj["name"] as? String) ?? "安卓设备"
            let port = (obj["port"] as? Int) ?? 8765
            let peerId = "android_\(senderIp)"
            store.upsertNearbyPeer(MacNearbyPeer(
                id: peerId,
                name: name,
                deviceModel: "Android · 灵犀隔空",
                ip: senderIp,
                port: port,
                kind: .androidApp,
                token: peerId,
                isTrustedContact: false,
                lastSeenAt: Date()
            ))
        }
    }

    // MARK: - HTTP/1.1 + SSE + MJPEG Dual-Stack Server (IPv4 + IPv6, Port 8766)

    private func startHttpServer(port: UInt16) {
        httpQueue.async { [weak self] in
            guard let self = self else { return }

            // Try dual-stack IPv6 socket (accepts BOTH IPv6 and IPv4 via IPV6_V6ONLY = 0), fallback to IPv4 if needed
            var fd = Darwin.socket(AF_INET6, SOCK_STREAM, IPPROTO_TCP)
            var usingDualStack = false
            var bound: Int32 = -1

            if fd >= 0 {
                var yes: Int32 = 1
                var no: Int32 = 0
                setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
                setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, &yes, socklen_t(MemoryLayout<Int32>.size))
                setsockopt(fd, IPPROTO_IPV6, IPV6_V6ONLY, &no, socklen_t(MemoryLayout<Int32>.size))

                var addr6 = sockaddr_in6()
                addr6.sin6_len = UInt8(MemoryLayout<sockaddr_in6>.size)
                addr6.sin6_family = sa_family_t(AF_INET6)
                addr6.sin6_port = port.bigEndian
                addr6.sin6_addr = in6addr_any

                bound = withUnsafePointer(to: &addr6) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in6>.size))
                    }
                }
                if bound == 0 {
                    usingDualStack = true
                } else {
                    Darwin.close(fd)
                    fd = -1
                }
            }

            if !usingDualStack {
                fd = Darwin.socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)
                guard fd >= 0 else { return }
                var yes: Int32 = 1
                setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
                setsockopt(fd, SOL_SOCKET, SO_REUSEPORT, &yes, socklen_t(MemoryLayout<Int32>.size))

                var addr = sockaddr_in()
                addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
                addr.sin_family = sa_family_t(AF_INET)
                addr.sin_port = port.bigEndian
                addr.sin_addr = in_addr(s_addr: INADDR_ANY)

                bound = withUnsafePointer(to: &addr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                    }
                }
            }

            self.serverFd = fd
            guard bound == 0, Darwin.listen(fd, 64) == 0 else {
                Darwin.close(fd)
                self.serverFd = -1
                DispatchQueue.main.async {
                    self.store.isServerRunning = false
                    self.store.statusBanner = "端口 \(port) 被占用，请在设置中更换端口"
                }
                return
            }

            DispatchQueue.main.async {
                self.store.isServerRunning = true
                self.refreshIp()
            }

            while self.running && self.serverFd >= 0 {
                var clientAddr = sockaddr_storage()
                var clientLen = socklen_t(MemoryLayout<sockaddr_storage>.size)
                let clientFd = withUnsafeMutablePointer(to: &clientAddr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.accept(fd, $0, &clientLen)
                    }
                }
                if clientFd < 0 { continue }

                let remoteIp = Self.extractIpString(from: &clientAddr)
                self.httpQueue.async {
                    self.handleHttpClient(clientFd, remoteIp: remoteIp)
                }
            }
        }
    }

    private static func extractIpString(from storage: inout sockaddr_storage) -> String {
        if storage.ss_family == sa_family_t(AF_INET6) {
            var buf = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
            withUnsafePointer(to: &storage) { ptr in
                ptr.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { sin6 in
                    var addr = sin6.pointee.sin6_addr
                    inet_ntop(AF_INET6, &addr, &buf, socklen_t(INET6_ADDRSTRLEN))
                }
            }
            let raw = String(cString: buf)
            if raw.lowercased().hasPrefix("::ffff:") {
                return String(raw.dropFirst(7))
            }
            return raw
        } else if storage.ss_family == sa_family_t(AF_INET) {
            var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
            withUnsafePointer(to: &storage) { ptr in
                ptr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { sin in
                    var addr = sin.pointee.sin_addr
                    inet_ntop(AF_INET, &addr, &buf, socklen_t(INET_ADDRSTRLEN))
                }
            }
            return String(cString: buf)
        }
        return "unknown"
    }

    private struct ParsedRequest {
        let method: String
        let path: String
        let query: [String: String]
        let headers: [String: String]
        let initialBody: Data

        var contentLength: Int64 { Int64(headers["content-length"] ?? "-1") ?? -1 }
        var isChunked: Bool { (headers["transfer-encoding"] ?? "").lowercased().contains("chunked") }
        var contentType: String { headers["content-type"] ?? "application/octet-stream" }

        func extractToken() -> String? {
            if let t = headers["x-contact-token"], !t.isEmpty { return t }
            if let t = query["token"], !t.isEmpty { return t }
            if let auth = headers["authorization"], auth.lowercased().hasPrefix("bearer ") {
                return String(auth.dropFirst(7)).trimmingCharacters(in: .whitespaces)
            }
            if let cookie = headers["cookie"] {
                for part in cookie.split(separator: ";") {
                    let kv = part.trimmingCharacters(in: .whitespaces).split(separator: "=", maxSplits: 1)
                    if kv.count == 2 && kv[0] == "ab_token" {
                        return String(kv[1]).removingPercentEncoding ?? String(kv[1])
                    }
                }
            }
            return nil
        }

        func extractRemoteToken() -> String? {
            if let t = headers["x-remote-token"], !t.isEmpty { return t }
            if let cookie = headers["cookie"] {
                for part in cookie.split(separator: ";") {
                    let kv = part.trimmingCharacters(in: .whitespaces).split(separator: "=", maxSplits: 1)
                    if kv.count == 2 && kv[0] == "ab_rtoken" {
                        return String(kv[1]).removingPercentEncoding ?? String(kv[1])
                    }
                }
            }
            return nil
        }

        var isExternalTunnel: Bool {
            if headers["cf-connecting-ip"] != nil || headers["cf-ray"] != nil { return true }
            if let host = headers["host"]?.lowercased(), host.contains("trycloudflare.com") { return true }
            return false
        }

        /// Only trust CF-Connecting-IP when connection actually arrived from local tunnel daemon (127.0.0.1 / ::1)!
        func clientKey(fallbackIp: String) -> String {
            if fallbackIp == "127.0.0.1" || fallbackIp == "::1" {
                if let cfIp = headers["cf-connecting-ip"]?.trimmingCharacters(in: .whitespaces), !cfIp.isEmpty {
                    return cfIp
                }
            }
            return fallbackIp
        }

        /// Reject cross-site browser CSRF requests (normalizing default :80 / :443 ports so valid proxies never false-403).
        func isSameOriginOrNonBrowser() -> Bool {
            guard let originRaw = headers["origin"]?.trimmingCharacters(in: .whitespaces), !originRaw.isEmpty else {
                return true
            }
            guard let hostRaw = headers["host"]?.trimmingCharacters(in: .whitespaces).lowercased(), !hostRaw.isEmpty else {
                return false
            }
            let lowOrigin = originRaw.lowercased()
            let isHttps = lowOrigin.hasPrefix("https://")
            let originAuthority = lowOrigin
                .replacingOccurrences(of: "https://", with: "")
                .replacingOccurrences(of: "http://", with: "")
                .split(separator: "/").first.map(String.init) ?? ""
            func stripDefaultPort(_ authority: String) -> String {
                if isHttps && authority.hasSuffix(":443") { return String(authority.dropLast(4)) }
                if !isHttps && authority.hasSuffix(":80") { return String(authority.dropLast(3)) }
                return authority
            }
            return stripDefaultPort(originAuthority) == stripDefaultPort(hostRaw)
        }
    }

    private func handleHttpClient(_ fd: Int32, remoteIp: String) {
        var one: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, socklen_t(MemoryLayout<Int32>.size))
        // Prevent stalled 5G sockets from blocking threads forever (30s recv for large uploads, 10s send; MJPEG tightens send to 5s)
        var rcvTv = timeval(tv_sec: 30, tv_usec: 0)
        var sndTv = timeval(tv_sec: 10, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &rcvTv, socklen_t(MemoryLayout<timeval>.size))
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &sndTv, socklen_t(MemoryLayout<timeval>.size))

        var handedOffToDedicatedThread = false
        defer {
            if !handedOffToDedicatedThread {
                Darwin.close(fd)
            }
        }

        autoreleasepool {
            guard let req = readHttpHeader(fd) else { return }

            if req.method == "OPTIONS" {
                sendResponse(fd, status: 403, reason: "Forbidden", contentType: "text/plain", body: Data())
                return
            }

            if (req.method == "POST" || req.path.hasPrefix("/api/remote/")) && !req.isSameOriginOrNonBrowser() {
                sendJson(fd, 403, "{\"ok\":false,\"error\":\"已拦截跨站请求\"}")
                return
            }

            switch (req.method, req.path) {
            case ("GET", "/api/remote/stream"):
                guard requireRemoteAuth(fd, req: req) else { return }
                // Detach long-lived MJPEG stream onto its own Thread so it NEVER consumes GCD's 64-thread httpQueue pool!
                handedOffToDedicatedThread = true
                Thread.detachNewThread { [weak self] in
                    defer { Darwin.close(fd) }
                    self?.handleRemoteStream(fd, req: req)
                }
                return

            case ("GET", "/api/events"):
                guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
                handedOffToDedicatedThread = true
                Thread.detachNewThread { [weak self] in
                    defer { Darwin.close(fd) }
                    self?.handleSse(fd, req: req)
                }
                return

            default:
                dispatchShortHttpRequest(fd, req: req, remoteIp: remoteIp)
            }
        }
    }

    private func dispatchShortHttpRequest(_ fd: Int32, req: ParsedRequest, remoteIp: String) {
        switch (req.method, req.path) {
        case ("GET", "/"), ("GET", "/index.html"), ("GET", "/pair"):
            sendResponse(fd, status: 200, reason: "OK", contentType: "text/html; charset=utf-8", body: Data(WebClientHtml.html.utf8))

        case ("GET", "/remote"), ("GET", "/remote/"):
            sendResponse(fd, status: 200, reason: "OK", contentType: "text/html; charset=utf-8", body: Data(RemoteClientHtml.html.utf8))

        case ("GET", "/api/remote/ping"):
            let authed = store.isValidRemoteToken(req.extractRemoteToken())
            let isTs = Self.isTailscaleIp(remoteIp) || ((req.headers["host"] ?? "").hasPrefix("100."))
            let isPub6 = Self.isPublicIpv6(remoteIp)
            let json = "{\"ok\":true,\"deviceName\":\"\(AppStore.escapeJson(store.settings.deviceName))\",\"remoteEnabled\":\(store.settings.remoteControlEnabled ? "true" : "false"),\"isExternal\":\(req.isExternalTunnel ? "true" : "false"),\"isTailscale\":\(isTs ? "true" : "false"),\"isIpv6Direct\":\(isPub6 ? "true" : "false"),\"authed\":\(authed ? "true" : "false")}"
            sendJson(fd, 200, json)

        case ("POST", "/api/remote/auth"):
            handleRemoteAuth(fd, req: req, remoteIp: remoteIp)

        case ("POST", "/api/remote/logout"):
            store.revokeRemoteToken(req.extractRemoteToken())
            sendResponse(fd, status: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: Data("{\"ok\":true}".utf8), extraHeaders: ["Set-Cookie": "ab_rtoken=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict"])

        case ("GET", "/api/remote/info"):
            guard requireRemoteAuth(fd, req: req) else { return }
            sendJson(fd, 200, RemoteControlEngine.shared.getSystemInfoJson())

        case ("GET", "/api/remote/frame"):
            guard requireRemoteAuth(fd, req: req) else { return }
            handleRemoteFrame(fd, req: req)

        case ("POST", "/api/remote/input"):
            guard requireRemoteAuth(fd, req: req) else { return }
            handleRemoteInput(fd, req: req)

        case ("GET", "/manifest.webmanifest"):
            let manifest = """
            {"name":"灵犀隔空 · \(AppStore.escapeJson(store.settings.deviceName))","short_name":"灵犀隔空","start_url":"/","display":"standalone","background_color":"#0B1120","theme_color":"#0A84FF","icons":[{"src":"/apple-touch-icon.png","sizes":"180x180","type":"image/png"}]}
            """
            sendResponse(fd, status: 200, reason: "OK", contentType: "application/manifest+json; charset=utf-8", body: Data(manifest.utf8), extraHeaders: ["Cache-Control": "public, max-age=3600"])

        case ("GET", "/apple-touch-icon.png"):
            sendResponse(fd, status: 200, reason: "OK", contentType: "image/png", body: Self.cachedTouchIconPng, extraHeaders: ["Cache-Control": "public, max-age=3600"])

        case ("GET", "/ping"), ("GET", "/api/ping"):
            let json = "{\"ok\":true,\"deviceName\":\"\(AppStore.escapeJson(store.settings.deviceName))\",\"url\":\"\(AppStore.escapeJson(store.bestUrl))\"}"
            sendResponse(fd, status: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: Data(json.utf8))

        // Direct Android -> Mac endpoints (LAN & private Tailscale only; external internet/public IPv6 requires PIN!)
        case ("POST", "/receive/file"):
            guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
            handleDirectAndroidFile(fd, req: req, remoteIp: remoteIp)

        case ("POST", "/receive/text"):
            guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
            handleDirectAndroidText(fd, req: req, remoteIp: remoteIp)

        // Zero-QR Web Hub endpoints (for iPhone & Android browsers! Protected by PIN when accessed over 5G external tunnel or public IPv6)
        case ("POST", "/api/guest/hello"):
            guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
            handleGuestHello(fd, req: req, remoteIp: remoteIp)

        case ("GET", "/api/status"):
            guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
            handleWebStatus(fd, req: req)

        case ("POST", "/api/upload"), ("POST", "/api/quick-upload"):
            guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
            handleWebUpload(fd, req: req, remoteIp: remoteIp)

        case ("POST", "/api/text"):
            guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
            handleWebText(fd, req: req, remoteIp: remoteIp)

        case ("GET", let p) where p.hasPrefix("/api/download/"):
            guard requireExternalPinIfNeeded(fd, req: req, remoteIp: remoteIp) else { return }
            let itemId = String(p.dropFirst("/api/download/".count))
            handleWebDownload(fd, req: req, itemId: itemId)

        case ("POST", let p) where p.hasPrefix("/api/items/") && p.hasSuffix("/ack"):
            let start = p.index(p.startIndex, offsetBy: "/api/items/".count)
            let end = p.index(p.endIndex, offsetBy: -"/ack".count)
            let itemId = String(p[start..<end])
            if let peer = store.resolveToken(req.extractToken()) {
                store.markDownloaded(itemId: itemId, peerId: peer.id)
                if !peer.isTrusted {
                    store.offerAddContactIfNeeded(
                        peerId: peer.id, peerName: peer.name, deviceModel: peer.model,
                        token: peer.token, ip: peer.ip ?? remoteIp, port: nil, peerKind: .webSession
                    )
                }
                sendJson(fd, 200, "{\"ok\":true}")
            } else {
                sendJson(fd, 401, "{\"ok\":false,\"error\":\"会话失效\"}")
            }

        default:
            sendJson(fd, 404, "{\"ok\":false,\"error\":\"Not Found\"}")
        }
    }

    // MARK: - Remote Control & 5G External Tunnel Security Handlers

    private func requireExternalPinIfNeeded(_ fd: Int32, req: ParsedRequest, remoteIp: String) -> Bool {
        if !req.isExternalTunnel && !Self.isPublicIpv6(remoteIp) { return true }
        if store.isValidRemoteToken(req.extractRemoteToken()) { return true }
        sendJson(fd, 401, "{\"ok\":false,\"needPin\":true,\"error\":\"5G 外网访问需要先输入 6 位远控密码\"}")
        return false
    }

    private func requireRemoteAuth(_ fd: Int32, req: ParsedRequest) -> Bool {
        guard store.settings.remoteControlEnabled else {
            sendJson(fd, 403, "{\"ok\":false,\"error\":\"Mac 端已暂停远程控制功能\"}")
            return false
        }
        guard store.isValidRemoteToken(req.extractRemoteToken()) else {
            sendJson(fd, 401, "{\"ok\":false,\"needPin\":true,\"error\":\"请先输入 6 位远控密码验证身份\"}")
            return false
        }
        return true
    }

    private func handleRemoteAuth(_ fd: Int32, req: ParsedRequest, remoteIp: String) {
        let data = readRequestBodyData(fd, req: req, maxBytes: 16 * 1024)
        let obj = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
        let pin = (obj["pin"] as? String) ?? ""
        let clientKey = req.clientKey(fallbackIp: remoteIp)
        let res = store.verifyRemotePin(pin, clientIp: clientKey)
        if let tok = res.token {
            let enc = tok.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? tok
            let secFlag = req.isExternalTunnel ? "; Secure" : ""
            let cookie = "ab_rtoken=\(enc); Path=/; Max-Age=2592000; HttpOnly; SameSite=Strict\(secFlag)"
            let body = "{\"ok\":true,\"deviceName\":\"\(AppStore.escapeJson(store.settings.deviceName))\"}"
            notifyUser(title: "灵犀远控 · 新设备已连入", body: "远程控制会话已通过 PIN 码验证（来源：\(clientKey)）")
            sendResponse(fd, status: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: Data(body.utf8), extraHeaders: ["Set-Cookie": cookie])
        } else {
            let err = AppStore.escapeJson(res.error ?? "验证失败")
            sendJson(fd, 401, "{\"ok\":false,\"error\":\"\(err)\"}")
        }
    }

    private func handleRemoteFrame(_ fd: Int32, req: ParsedRequest) {
        let w = Int(req.query["w"] ?? "1920") ?? 1920
        let qInt = Int(req.query["q"] ?? "86") ?? 86
        let usePng = (req.query["fmt"] ?? "").lowercased() == "png"
        let since = UInt64(req.query["since"] ?? "0") ?? 0
        let quality = Double(max(40, min(98, qInt))) / 100.0

        let frame = RemoteControlEngine.shared.fetchLatestFrame(targetWidth: w, quality: quality, usePng: usePng, sinceSeq: since)
        if let err = frame.error {
            sendJson(fd, 503, "{\"ok\":false,\"error\":\"\(AppStore.escapeJson(err))\"}")
            return
        }
        guard let data = frame.data else {
            sendResponse(fd, status: 204, reason: "No Content", contentType: "text/plain", body: Data(), extraHeaders: [
                "X-Frame-Seq": "\(frame.seq)",
                "X-Screen-W": "\(frame.w)",
                "X-Screen-H": "\(frame.h)"
            ])
            return
        }
        sendResponse(fd, status: 200, reason: "OK", contentType: frame.mime, body: data, extraHeaders: [
            "Cache-Control": "no-store, no-cache",
            "X-Frame-Seq": "\(frame.seq)",
            "X-Screen-W": "\(frame.w)",
            "X-Screen-H": "\(frame.h)",
            "Access-Control-Expose-Headers": "X-Frame-Seq, X-Screen-W, X-Screen-H"
        ])
    }

    /// Persistent low-latency MJPEG push stream (dedicated thread, single active stream gen, TCP_NODELAY, 6s send timeout, autoreleasepool per frame!).
    private func handleRemoteStream(_ fd: Int32, req: ParsedRequest) {
        let w = Int(req.query["w"] ?? "1920") ?? 1920
        let qInt = Int(req.query["q"] ?? "88") ?? 88
        let smart = (req.query["smart"] ?? "1") != "0"
        let usePng = (req.query["fmt"] ?? "").lowercased() == "png"
        let quality = Double(max(40, min(98, qInt))) / 100.0

        // Evict any older stale MJPEG stream immediately so threads never accumulate!
        let myGen = RemoteControlEngine.shared.beginNewStreamGeneration()

        // Keep kernel TCP send buffer tight and 5s send timeout so stale frames/dead 5G links exit cleanly!
        var sndBuf: Int32 = 131072
        setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sndBuf, socklen_t(MemoryLayout<Int32>.size))
        var streamSndTv = timeval(tv_sec: 5, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &streamSndTv, socklen_t(MemoryLayout<timeval>.size))

        let boundary = "airbridgeframe"
        let head = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: multipart/x-mixed-replace; boundary=\(boundary)\r\n" +
            "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
            "Pragma: no-cache\r\n" +
            "X-Accel-Buffering: no\r\n" +
            "Connection: close\r\n\r\n"
        guard sendAll(fd, Data(head.utf8)) else { return }

        var lastSeq: UInt64 = 0
        while running && store.settings.remoteControlEnabled && RemoteControlEngine.shared.isStreamGenerationCurrent(myGen) {
            var shouldBreak = false
            autoreleasepool {
                let frame = RemoteControlEngine.shared.waitForNextFrame(
                    targetWidth: w,
                    quality: quality,
                    smartMode: smart,
                    usePng: usePng,
                    afterSeq: lastSeq,
                    streamGen: myGen,
                    timeoutSec: 2.0
                )
                if frame.error != nil {
                    shouldBreak = true
                    return
                }
                guard let data = frame.data else {
                    var peek: UInt8 = 0
                    let r = Darwin.recv(fd, &peek, 1, MSG_PEEK | MSG_DONTWAIT)
                    if r == 0 || (r < 0 && errno != EAGAIN && errno != EWOULDBLOCK) {
                        shouldBreak = true
                    }
                    return
                }
                lastSeq = frame.seq
                let partHeader = "--\(boundary)\r\nContent-Type: \(frame.mime)\r\nContent-Length: \(data.count)\r\n\r\n"
                if !sendAll(fd, Data(partHeader.utf8)) || !sendAll(fd, data) || !sendAll(fd, Data("\r\n".utf8)) {
                    shouldBreak = true
                }
            }
            if shouldBreak { break }
        }
    }

    private func handleRemoteInput(_ fd: Int32, req: ParsedRequest) {
        let data = readRequestBodyData(fd, req: req, maxBytes: 64 * 1024)
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            sendJson(fd, 400, "{\"ok\":false,\"error\":\"请求格式无效\"}")
            return
        }
        let result = RemoteControlEngine.shared.handleInputCommand(obj)
        sendJson(fd, result.ok ? 200 : 400, "{\"ok\":\(result.ok ? "true" : "false"),\"message\":\"\(AppStore.escapeJson(result.message))\"}")
    }

    // MARK: - Direct Android -> Mac Handlers

    private func handleDirectAndroidFile(_ fd: Int32, req: ParsedRequest, remoteIp: String) {
        let sender = (req.headers["x-sender-name"]?.removingPercentEncoding) ?? "安卓手机"
        let rawName = (req.headers["x-file-name"]?.removingPercentEncoding) ?? "android_\(Int(Date().timeIntervalSince1970)).bin"
        let dest = uniqueFileUrl(in: store.downloadsDir, fileName: rawName)
        let bytes = streamRequestBodyToFile(fd, req: req, dest: dest)

        guard bytes > 0 else {
            try? FileManager.default.removeItem(at: dest)
            sendJson(fd, 400, "{\"ok\":false,\"error\":\"空文件\"}")
            return
        }

        let peerId = "android_\(remoteIp)"
        let existingContact = store.contacts.first { $0.id == peerId || $0.lastIp == remoteIp }
        let item = MacTransferItem(
            id: UUID().uuidString,
            direction: .incoming,
            kind: .file,
            contactId: existingContact?.id ?? peerId,
            contactName: existingContact?.name ?? sender,
            peerModel: "Android · 灵犀隔空",
            peerIp: remoteIp,
            peerPort: 8765,
            peerKind: .androidApp,
            peerToken: existingContact?.token ?? peerId,
            isFromTrustedContact: existingContact != nil,
            fileName: dest.lastPathComponent,
            mimeType: AppStore.guessMime(dest.lastPathComponent),
            sizeBytes: bytes,
            textContent: nil,
            localPath: dest.path,
            createdAt: Date(),
            downloadedByPeer: true
        )
        store.recordTransfer(item)
        if existingContact == nil {
            store.offerAddContactIfNeeded(
                peerId: peerId, peerName: sender, deviceModel: "Android · 灵犀隔空",
                token: peerId, ip: remoteIp, port: 8765, peerKind: .androidApp
            )
        }
        notifyUser(title: "灵犀隔空 · 收到文件", body: "\(item.contactName): \(dest.lastPathComponent)（已存入 下载/AirBridge）")
        sendJson(fd, 200, "{\"ok\":true,\"fileName\":\"\(AppStore.escapeJson(dest.lastPathComponent))\"}")
    }

    private func handleDirectAndroidText(_ fd: Int32, req: ParsedRequest, remoteIp: String) {
        let data = readRequestBodyData(fd, req: req, maxBytes: 2 * 1024 * 1024)
        let obj = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
        let text = ((obj["text"] as? String) ?? String(data: data, encoding: .utf8) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let sender = (obj["senderName"] as? String) ?? (req.headers["x-sender-name"]?.removingPercentEncoding) ?? "安卓手机"

        guard !text.isEmpty else {
            sendJson(fd, 400, "{\"ok\":false,\"error\":\"文本为空\"}")
            return
        }

        let peerId = "android_\(remoteIp)"
        let existingContact = store.contacts.first {
            $0.id == peerId || $0.lastIp == remoteIp || ($0.peerKind == .androidApp && $0.name == sender)
        }
        let allowAutoOpen = (existingContact != nil) || Self.isTailscaleIp(remoteIp) || store.isValidRemoteToken(req.extractRemoteToken())
        handleIncomingTextSideEffects(text: text, sender: existingContact?.name ?? sender, allowAutoOpen: allowAutoOpen)
        let item = MacTransferItem(
            id: UUID().uuidString,
            direction: .incoming,
            kind: .text,
            contactId: existingContact?.id ?? peerId,
            contactName: existingContact?.name ?? sender,
            peerModel: "Android · 灵犀隔空",
            peerIp: remoteIp,
            peerPort: 8765,
            peerKind: .androidApp,
            peerToken: existingContact?.token ?? peerId,
            isFromTrustedContact: existingContact != nil,
            fileName: "文本消息",
            mimeType: "text/plain",
            sizeBytes: Int64(text.utf8.count),
            textContent: text,
            localPath: nil,
            createdAt: Date(),
            downloadedByPeer: true
        )
        store.recordTransfer(item)
        if existingContact == nil {
            store.offerAddContactIfNeeded(
                peerId: peerId, peerName: sender, deviceModel: "Android · 灵犀隔空",
                token: peerId, ip: remoteIp, port: 8765, peerKind: .androidApp
            )
        }
        sendJson(fd, 200, "{\"ok\":true}")
    }

    // MARK: - Zero-QR Web Hub Handlers (iPhone / Android Browser -> Mac)

    private func handleGuestHello(_ fd: Int32, req: ParsedRequest, remoteIp: String) {
        let data = readRequestBodyData(fd, req: req, maxBytes: 64 * 1024)
        let obj = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
        let deviceName = (obj["deviceName"] as? String) ?? "我的手机"
        let deviceModel = (obj["deviceModel"] as? String) ?? "iPhone · Safari"

        let peer = store.registerOrRefreshWebGuest(
            existingToken: req.extractToken(),
            deviceName: deviceName,
            deviceModel: deviceModel,
            remoteIp: remoteIp
        )
        let encodedTok = peer.token.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? peer.token
        let shortcutUrl = "\(store.bestUrl)/api/quick-upload?token=\(encodedTok)"
        let resp = """
        {"ok":true,"token":"\(AppStore.escapeJson(peer.token))","contactId":"\(AppStore.escapeJson(peer.id))","contactName":"\(AppStore.escapeJson(peer.name))","isTrusted":\(peer.isTrusted ? "true" : "false"),"autoAccept":\(peer.autoAccept ? "true" : "false"),"macName":"\(AppStore.escapeJson(store.settings.deviceName))","shortcutUploadUrl":"\(AppStore.escapeJson(shortcutUrl))"}
        """
        let cookie = "ab_token=\(encodedTok); Path=/; Max-Age=315360000; SameSite=Lax"
        sendResponse(fd, status: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: Data(resp.utf8), extraHeaders: ["Set-Cookie": cookie])
    }

    private func handleWebStatus(_ fd: Int32, req: ParsedRequest) {
        guard let peer = store.resolveToken(req.extractToken()) else {
            sendJson(fd, 401, "{\"ok\":false,\"error\":\"会话失效\"}")
            return
        }
        let items = store.hubItemsForPeer(peer.id).prefix(50)
        let itemsJson = items.map { AppStore.transferToJsonString($0) }.joined(separator: ",")
        let encodedTok = peer.token.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? peer.token
        let shortcutUrl = "\(store.bestUrl)/api/quick-upload?token=\(encodedTok)"
        let resp = """
        {"ok":true,"macName":"\(AppStore.escapeJson(store.settings.deviceName))","contact":{"id":"\(AppStore.escapeJson(peer.id))","name":"\(AppStore.escapeJson(peer.name))","isTrusted":\(peer.isTrusted ? "true" : "false"),"autoAccept":true,"shortcutUploadUrl":"\(AppStore.escapeJson(shortcutUrl))"},"items":[\(itemsJson)]}
        """
        sendJson(fd, 200, resp)
    }

    private func handleSse(_ fd: Int32, req: ParsedRequest) {
        guard let peer = store.resolveToken(req.extractToken()) else {
            sendJson(fd, 401, "{\"ok\":false,\"error\":\"会话失效\"}")
            return
        }
        let head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nX-Content-Type-Options: nosniff\r\n\r\n"
        guard sendAll(fd, Data(head.utf8)) else { return }

        let hello = "data: {\"type\":\"connected\",\"contactId\":\"\(AppStore.escapeJson(peer.id))\",\"isTrusted\":\(peer.isTrusted ? "true" : "false")}\n\n"
        guard sendAll(fd, Data(hello.utf8)) else { return }

        store.markOnline(peer.id, online: true)
        let writeLock = NSLock()
        var closed = false

        let listenerId = store.addSseListener { targetId, payload in
            guard targetId == "*" || targetId == peer.id else { return }
            writeLock.lock()
            if !closed {
                if !self.sendAll(fd, Data("data: \(payload)\n\n".utf8)) {
                    closed = true
                }
            }
            writeLock.unlock()
        }

        defer {
            store.removeSseListener(listenerId)
            store.markOnline(peer.id, online: false)
        }

        while running && !closed {
            Thread.sleep(forTimeInterval: 15.0)
            writeLock.lock()
            if !closed {
                if !sendAll(fd, Data(": ping\n\n".utf8)) {
                    closed = true
                }
            }
            writeLock.unlock()
        }
    }

    private func handleWebUpload(_ fd: Int32, req: ParsedRequest, remoteIp: String) {
        guard let peer = store.resolveToken(req.extractToken()) else {
            sendJson(fd, 401, "{\"ok\":false,\"error\":\"请刷新页面重新连接\"}")
            return
        }
        let rawName = (req.headers["x-file-name"]?.removingPercentEncoding)
            ?? req.query["name"]
            ?? "phone_\(Int(Date().timeIntervalSince1970)).bin"
        let dest = uniqueFileUrl(in: store.downloadsDir, fileName: rawName)
        let bytes = streamRequestBodyToFile(fd, req: req, dest: dest)
        guard bytes > 0 else {
            try? FileManager.default.removeItem(at: dest)
            sendJson(fd, 400, "{\"ok\":false,\"error\":\"空文件\"}")
            return
        }

        let item = MacTransferItem(
            id: UUID().uuidString,
            direction: .incoming,
            kind: .file,
            contactId: peer.id,
            contactName: peer.name,
            peerModel: peer.model,
            peerIp: peer.ip ?? remoteIp,
            peerPort: nil,
            peerKind: .webSession,
            peerToken: peer.token,
            isFromTrustedContact: peer.isTrusted,
            fileName: dest.lastPathComponent,
            mimeType: req.headers["x-mime-type"] ?? AppStore.guessMime(dest.lastPathComponent),
            sizeBytes: bytes,
            textContent: nil,
            localPath: dest.path,
            createdAt: Date(),
            downloadedByPeer: true
        )
        store.recordTransfer(item)
        if !peer.isTrusted {
            store.offerAddContactIfNeeded(
                peerId: peer.id, peerName: peer.name, deviceModel: peer.model,
                token: peer.token, ip: peer.ip ?? remoteIp, port: nil, peerKind: .webSession
            )
        }
        notifyUser(title: "灵犀隔空 · 收到文件", body: "\(peer.name): \(dest.lastPathComponent)（已存入 下载/AirBridge）")
        sendJson(fd, 200, "{\"ok\":true,\"item\":\(AppStore.transferToJsonString(item))}")
    }

    private func handleWebText(_ fd: Int32, req: ParsedRequest, remoteIp: String) {
        guard let peer = store.resolveToken(req.extractToken()) else {
            sendJson(fd, 401, "{\"ok\":false,\"error\":\"请刷新页面重新连接\"}")
            return
        }
        let data = readRequestBodyData(fd, req: req, maxBytes: 2 * 1024 * 1024)
        let obj = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
        let text = ((obj["text"] as? String) ?? String(data: data, encoding: .utf8) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else {
            sendJson(fd, 400, "{\"ok\":false,\"error\":\"文本为空\"}")
            return
        }

        let allowAutoOpen = peer.isTrusted || Self.isTailscaleIp(remoteIp) || store.isValidRemoteToken(req.extractRemoteToken())
        handleIncomingTextSideEffects(text: text, sender: peer.name, allowAutoOpen: allowAutoOpen)

        let item = MacTransferItem(
            id: UUID().uuidString,
            direction: .incoming,
            kind: .text,
            contactId: peer.id,
            contactName: peer.name,
            peerModel: peer.model,
            peerIp: peer.ip ?? remoteIp,
            peerPort: nil,
            peerKind: .webSession,
            peerToken: peer.token,
            isFromTrustedContact: peer.isTrusted,
            fileName: "文本消息",
            mimeType: "text/plain",
            sizeBytes: Int64(text.utf8.count),
            textContent: text,
            localPath: nil,
            createdAt: Date(),
            downloadedByPeer: true
        )
        store.recordTransfer(item)
        if !peer.isTrusted {
            store.offerAddContactIfNeeded(
                peerId: peer.id, peerName: peer.name, deviceModel: peer.model,
                token: peer.token, ip: peer.ip ?? remoteIp, port: nil, peerKind: .webSession
            )
        }
        sendJson(fd, 200, "{\"ok\":true,\"item\":\(AppStore.transferToJsonString(item))}")
    }

    private func handleWebDownload(_ fd: Int32, req: ParsedRequest, itemId: String) {
        guard let peer = store.resolveToken(req.extractToken()) else {
            sendJson(fd, 401, "{\"ok\":false,\"error\":\"未授权\"}")
            return
        }
        guard let item = store.transferById(itemId),
              (item.isShared || item.contactId == peer.id || item.contactId == "*"),
              let path = item.localPath,
              FileManager.default.fileExists(atPath: path),
              let fh = FileHandle(forReadingAtPath: path) else {
            sendJson(fd, 404, "{\"ok\":false,\"error\":\"文件不存在\"}")
            return
        }
        defer { try? fh.close() }

        let totalLen = (try? FileManager.default.attributesOfItem(atPath: path)[.size] as? Int64) ?? 0
        var start: Int64 = 0
        var end: Int64 = max(0, totalLen - 1)
        var partial = false

        if let range = req.headers["range"], range.hasPrefix("bytes=") {
            let parts = range.dropFirst(6).split(separator: "-", omittingEmptySubsequences: false)
            if let s = Int64(parts[0]) {
                start = min(max(0, s), max(0, totalLen - 1))
                if parts.count > 1, let e = Int64(parts[1]) {
                    end = min(max(start, e), max(0, totalLen - 1))
                }
                partial = true
            }
        }

        let contentLen = max(0, end - start + 1)
        let encName = item.fileName.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? item.fileName
        let disp = req.query["inline"] == "1" ? "inline" : "attachment"

        var header = partial
            ? "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes \(start)-\(end)/\(totalLen)\r\n"
            : "HTTP/1.1 200 OK\r\n"
        header += "Content-Type: \(item.mimeType)\r\n"
        header += "Content-Length: \(contentLen)\r\n"
        header += "Accept-Ranges: bytes\r\n"
        header += "Content-Disposition: \(disp); filename*=UTF-8''\(encName)\r\n"
        header += "X-Content-Type-Options: nosniff\r\n"
        header += "Connection: close\r\n\r\n"

        guard sendAll(fd, Data(header.utf8)) else { return }

        try? fh.seek(toOffset: UInt64(start))
        var remaining = contentLen
        while remaining > 0 {
            let chunk = fh.readData(ofLength: Int(min(65536, remaining)))
            if chunk.isEmpty { break }
            if !sendAll(fd, chunk) { break }
            remaining -= Int64(chunk.count)
        }
    }

    // MARK: - Direct Mac -> Android App HTTP Push

    private func ensureAndroidSessionToken(ip: String, port: Int) -> String? {
        if let cached = store.getAndroidToken(for: ip), !cached.isEmpty {
            return cached
        }
        guard let url = URL(string: "http://\(ip):\(port)/api/guest/hello") else { return nil }
        var req = URLRequest(url: url, timeoutInterval: 6)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let bodyObj: [String: String] = [
            "deviceName": store.settings.deviceName,
            "deviceModel": "macOS · 灵犀隔空"
        ]
        req.httpBody = try? JSONSerialization.data(withJSONObject: bodyObj)

        let sem = DispatchSemaphore(value: 0)
        var resultToken: String? = nil
        URLSession.shared.dataTask(with: req) { data, _, _ in
            defer { sem.signal() }
            if let data = data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let tok = obj["token"] as? String, !tok.isEmpty {
                resultToken = tok
            }
        }.resume()
        _ = sem.wait(timeout: .now() + 7)
        if let tok = resultToken {
            store.setAndroidToken(tok, for: ip)
        }
        return resultToken
    }

    func pushFileToAndroid(ip: String, port: Int, fileUrl: URL) -> (Bool, String) {
        guard let token = ensureAndroidSessionToken(ip: ip, port: port) else {
            return (false, "无法连上安卓端端口（可能被安卓 VPN 或路由器拦截）")
        }
        guard let url = URL(string: "http://\(ip):\(port)/api/upload") else {
            return (false, "地址无效")
        }
        let fileName = fileUrl.lastPathComponent
        let encodedName = fileName.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? fileName
        let mime = AppStore.guessMime(fileName)

        var req = URLRequest(url: url, timeoutInterval: 90)
        req.httpMethod = "POST"
        req.setValue(token, forHTTPHeaderField: "X-Contact-Token")
        req.setValue(encodedName, forHTTPHeaderField: "X-File-Name")
        req.setValue(mime, forHTTPHeaderField: "X-Mime-Type")
        req.setValue(mime, forHTTPHeaderField: "Content-Type")

        let sem = DispatchSemaphore(value: 0)
        var ok = false
        var msg = "发送失败"
        URLSession.shared.uploadTask(with: req, fromFile: fileUrl) { data, resp, err in
            defer { sem.signal() }
            if let err = err {
                msg = err.localizedDescription
                return
            }
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if code >= 200 && code < 300 {
                ok = true
                msg = "已送达安卓"
            } else if code == 401 {
                self.store.setAndroidToken("", for: ip)
                msg = "安卓会话已重置，请重试"
            } else {
                if let data = data,
                   let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                   let e = obj["error"] as? String {
                    msg = e
                } else {
                    msg = "安卓返回状态码 \(code)"
                }
            }
        }.resume()
        _ = sem.wait(timeout: .now() + 95)
        return (ok, msg)
    }

    func pushTextToAndroid(ip: String, port: Int, text: String) -> (Bool, String) {
        guard let token = ensureAndroidSessionToken(ip: ip, port: port) else {
            return (false, "无法连上安卓端端口")
        }
        guard let url = URL(string: "http://\(ip):\(port)/api/text") else {
            return (false, "地址无效")
        }
        var req = URLRequest(url: url, timeoutInterval: 15)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue(token, forHTTPHeaderField: "X-Contact-Token")
        req.httpBody = try? JSONSerialization.data(withJSONObject: ["text": text])

        let sem = DispatchSemaphore(value: 0)
        var ok = false
        var msg = "发送失败"
        URLSession.shared.dataTask(with: req) { data, resp, err in
            defer { sem.signal() }
            if let err = err {
                msg = err.localizedDescription
                return
            }
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            if code >= 200 && code < 300 {
                ok = true
                msg = "已送达安卓"
            } else {
                msg = "安卓返回状态码 \(code)"
            }
        }.resume()
        _ = sem.wait(timeout: .now() + 18)
        return (ok, msg)
    }

    // MARK: - Mac Side Effects (Clipboard + Auto-Open Webpage + Native Notification!)

    private func handleIncomingTextSideEffects(text: String, sender: String, allowAutoOpen: Bool) {
        let s = store.settings
        if s.autoCopyText {
            DispatchQueue.main.async {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(text, forType: .string)
            }
        }

        if s.autoOpenUrls, let url = Self.extractFirstUrl(from: text) {
            if allowAutoOpen {
                DispatchQueue.main.async {
                    NSWorkspace.shared.open(url)
                }
                notifyUser(title: "灵犀隔空 · 已自动打开网页", body: "\(sender): \(url.absoluteString.prefix(70))")
            } else {
                notifyUser(title: "灵犀隔空 · 收到未登记设备的链接", body: "\(sender) 发来链接（已存入记录，请确认后点击打开）")
            }
        } else {
            notifyUser(title: "灵犀隔空 · 已复制到剪贴板", body: "\(sender): \(text.prefix(70))")
        }
    }

    func notifyUser(title: String, body: String) {
        guard store.settings.showNotifications else { return }
        // Parameterized argv passing to osascript — 100% immune to AppleScript string/command injection!
        let cleanTitle = String(title.replacingOccurrences(of: "\r", with: " ").replacingOccurrences(of: "\n", with: " ").prefix(120))
        let cleanBody = String(body.replacingOccurrences(of: "\r", with: " ").replacingOccurrences(of: "\n", with: " ").prefix(240))
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/osascript")
        p.arguments = [
            "-e", "on run argv",
            "-e", "display notification (item 1 of argv) with title (item 2 of argv)",
            "-e", "end run",
            "--", cleanBody, cleanTitle
        ]
        try? p.run()
    }

    // MARK: - Low-level Socket I/O

    private func readHttpHeader(_ fd: Int32) -> ParsedRequest? {
        var buffer = Data()
        let sep = Data("\r\n\r\n".utf8)
        var tmp = [UInt8](repeating: 0, count: 8192)

        while buffer.count < 65536 {
            let n = Darwin.recv(fd, &tmp, tmp.count, 0)
            if n <= 0 { break }
            buffer.append(tmp, count: n)
            if let range = buffer.range(of: sep) {
                let headData = buffer[..<range.lowerBound]
                let extraBody = Data(buffer[range.upperBound...])
                guard let headStr = String(data: headData, encoding: .utf8) else { return nil }
                let lines = headStr.components(separatedBy: "\r\n")
                guard let reqLine = lines.first else { return nil }
                let parts = reqLine.split(separator: " ")
                guard parts.count >= 2 else { return nil }

                let method = String(parts[0]).uppercased()
                let rawTarget = String(parts[1])
                var path = rawTarget
                var query: [String: String] = [:]
                if let qIdx = rawTarget.firstIndex(of: "?") {
                    path = String(rawTarget[..<qIdx])
                    let qStr = String(rawTarget[rawTarget.index(after: qIdx)...])
                    for pair in qStr.split(separator: "&") {
                        let kv = pair.split(separator: "=", maxSplits: 1)
                        if let k = kv.first {
                            let key = String(k).removingPercentEncoding ?? String(k)
                            let val = kv.count > 1 ? (String(kv[1]).removingPercentEncoding ?? String(kv[1])) : ""
                            query[key] = val
                        }
                    }
                }

                var headers: [String: String] = [:]
                for line in lines.dropFirst() {
                    if let colon = line.firstIndex(of: ":") {
                        let k = String(line[..<colon]).trimmingCharacters(in: .whitespaces).lowercased()
                        let v = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespaces)
                        headers[k] = v
                    }
                }
                return ParsedRequest(method: method, path: path, query: query, headers: headers, initialBody: extraBody)
            }
        }
        return nil
    }

    private func streamRequestBodyToFile(_ fd: Int32, req: ParsedRequest, dest: URL) -> Int64 {
        FileManager.default.createFile(atPath: dest.path, contents: nil)
        guard let fh = FileHandle(forWritingAtPath: dest.path) else { return 0 }
        defer { try? fh.close() }

        var total: Int64 = 0
        if req.isChunked {
            var buf = req.initialBody
            func fill(_ needed: Int) -> Bool {
                var tmp = [UInt8](repeating: 0, count: 65536)
                while buf.count < needed {
                    let n = Darwin.recv(fd, &tmp, tmp.count, 0)
                    if n <= 0 { return false }
                    buf.append(tmp, count: n)
                }
                return true
            }
            let crlf = Data("\r\n".utf8)
            while true {
                var lineRange = buf.range(of: crlf)
                while lineRange == nil {
                    var tmp = [UInt8](repeating: 0, count: 8192)
                    let n = Darwin.recv(fd, &tmp, tmp.count, 0)
                    if n <= 0 { return total }
                    buf.append(tmp, count: n)
                    lineRange = buf.range(of: crlf)
                }
                let sizeStr = String(data: buf[..<lineRange!.lowerBound], encoding: .utf8)?
                    .split(separator: ";").first?.trimmingCharacters(in: .whitespaces) ?? "0"
                buf.removeSubrange(..<lineRange!.upperBound)
                guard let chunkLen = Int(sizeStr, radix: 16), chunkLen > 0 else { break }
                if !fill(chunkLen + 2) { break }
                fh.write(buf.prefix(chunkLen))
                total += Int64(chunkLen)
                buf.removeFirst(chunkLen + 2)
            }
        } else if req.contentLength > 0 {
            var remaining = req.contentLength
            if !req.initialBody.isEmpty {
                let take = Int(min(Int64(req.initialBody.count), remaining))
                fh.write(req.initialBody.prefix(take))
                total += Int64(take)
                remaining -= Int64(take)
            }
            var tmp = [UInt8](repeating: 0, count: 65536)
            while remaining > 0 {
                let toRead = Int(min(Int64(tmp.count), remaining))
                let n = Darwin.recv(fd, &tmp, toRead, 0)
                if n <= 0 { break }
                fh.write(Data(bytes: tmp, count: n))
                total += Int64(n)
                remaining -= Int64(n)
            }
        }
        return total
    }

    private func readRequestBodyData(_ fd: Int32, req: ParsedRequest, maxBytes: Int) -> Data {
        var out = Data()
        if req.isChunked {
            var buf = req.initialBody
            func fill(_ needed: Int) -> Bool {
                var tmp = [UInt8](repeating: 0, count: 8192)
                while buf.count < needed {
                    let n = Darwin.recv(fd, &tmp, tmp.count, 0)
                    if n <= 0 { return false }
                    buf.append(tmp, count: n)
                }
                return true
            }
            let crlf = Data("\r\n".utf8)
            while out.count < maxBytes {
                var lineRange = buf.range(of: crlf)
                while lineRange == nil {
                    var tmp = [UInt8](repeating: 0, count: 8192)
                    let n = Darwin.recv(fd, &tmp, tmp.count, 0)
                    if n <= 0 { return out }
                    buf.append(tmp, count: n)
                    lineRange = buf.range(of: crlf)
                }
                let sizeStr = String(data: buf[..<lineRange!.lowerBound], encoding: .utf8)?
                    .split(separator: ";").first?.trimmingCharacters(in: .whitespaces) ?? "0"
                buf.removeSubrange(..<lineRange!.upperBound)
                guard let chunkLen = Int(sizeStr, radix: 16), chunkLen > 0 else { break }
                if !fill(chunkLen + 2) { break }
                let take = min(chunkLen, maxBytes - out.count)
                out.append(buf.prefix(take))
                buf.removeFirst(chunkLen + 2)
            }
        } else if req.contentLength > 0 {
            let target = min(Int(req.contentLength), maxBytes)
            if !req.initialBody.isEmpty {
                out.append(req.initialBody.prefix(target))
            }
            var tmp = [UInt8](repeating: 0, count: 8192)
            while out.count < target {
                let n = Darwin.recv(fd, &tmp, min(tmp.count, target - out.count), 0)
                if n <= 0 { break }
                out.append(tmp, count: n)
            }
        } else {
            out = req.initialBody
        }
        return out
    }

    private func sendJson(_ fd: Int32, _ status: Int, _ json: String) {
        sendResponse(fd, status: status, reason: status < 300 ? "OK" : "Error", contentType: "application/json; charset=utf-8", body: Data(json.utf8))
    }

    private func sendResponse(
        _ fd: Int32,
        status: Int,
        reason: String,
        contentType: String,
        body: Data,
        extraHeaders: [String: String] = [:]
    ) {
        var head = "HTTP/1.1 \(status) \(reason)\r\n"
        if status != 204 {
            head += "Content-Type: \(contentType)\r\n"
            head += "Content-Length: \(body.count)\r\n"
        }
        if extraHeaders["Cache-Control"] == nil {
            head += "Cache-Control: no-store\r\n"
        }
        head += "X-Content-Type-Options: nosniff\r\n"
        head += "X-Frame-Options: DENY\r\n"
        for (k, v) in extraHeaders {
            head += "\(k): \(v)\r\n"
        }
        head += "Connection: close\r\n\r\n"
        _ = sendAll(fd, Data(head.utf8))
        if status != 204 && !body.isEmpty {
            _ = sendAll(fd, body)
        }
    }

    @discardableResult
    private func sendAll(_ fd: Int32, _ data: Data) -> Bool {
        return data.withUnsafeBytes { rawBuf -> Bool in
            guard let base = rawBuf.baseAddress else { return true }
            var sent = 0
            while sent < data.count {
                let n = Darwin.send(fd, base.advanced(by: sent), data.count - sent, 0)
                if n <= 0 { return false }
                sent += n
            }
            return true
        }
    }

    private func uniqueFileUrl(in dir: URL, fileName: String) -> URL {
        let base = (fileName as NSString).lastPathComponent
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "\\", with: "_")
        let clean = base.isEmpty ? "file_\(Int(Date().timeIntervalSince1970))" : base
        var candidate = dir.appendingPathComponent(clean)
        if !FileManager.default.fileExists(atPath: candidate.path) { return candidate }
        let stem = (clean as NSString).deletingPathExtension
        let ext = (clean as NSString).pathExtension
        var idx = 1
        while FileManager.default.fileExists(atPath: candidate.path) {
            let name = ext.isEmpty ? "\(stem)_\(idx)" : "\(stem)_\(idx).\(ext)"
            candidate = dir.appendingPathComponent(name)
            idx += 1
        }
        return candidate
    }

    // MARK: - Static Utilities

    static func extractFirstUrl(from text: String) -> URL? {
        guard let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue) else {
            return nil
        }
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        for match in detector.matches(in: text, options: [], range: range) {
            if let url = match.url, let scheme = url.scheme?.lowercased(), (scheme == "http" || scheme == "https") {
                return url
            }
        }
        return nil
    }

    static func isPublicIpv6(_ ip: String) -> Bool {
        guard ip.contains(":") else { return false }
        let low = ip.lowercased()
        // Global unicast IPv6 starts with 2xxx: or 3xxx:
        return low.hasPrefix("2") || low.hasPrefix("3")
    }

    static func detectGlobalIpv6() -> String? {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        var candidates: [(priority: Int, ip: String)] = []
        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let cur = ptr {
            let iface = cur.pointee
            let flags = Int32(iface.ifa_flags)
            let isUp = (flags & IFF_UP) != 0
            let isLoopback = (flags & IFF_LOOPBACK) != 0
            if isUp && !isLoopback, let addrPtr = iface.ifa_addr, addrPtr.pointee.sa_family == UInt8(AF_INET6) {
                let name = String(cString: iface.ifa_name)
                if name.hasPrefix("en") {
                    var hostBuf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    if getnameinfo(addrPtr, socklen_t(addrPtr.pointee.sa_len), &hostBuf, socklen_t(hostBuf.count), nil, 0, NI_NUMERICHOST) == 0 {
                        let raw = String(cString: hostBuf)
                        let ip = raw.split(separator: "%").first.map(String.init) ?? raw
                        if isPublicIpv6(ip) {
                            // Prefer stable DHCPv6 (contains "::") or first secured autoconf address on en0/en1
                            let basePrio = name == "en0" ? 0 : (name == "en1" ? 10 : 20)
                            let bonus = ip.contains("::") ? 0 : 1
                            candidates.append((basePrio + bonus, ip))
                        }
                    }
                }
            }
            ptr = iface.ifa_next
        }
        return candidates.sorted { $0.priority < $1.priority }.first?.ip
    }

    static func isTailscaleIp(_ ip: String) -> Bool {
        let parts = ip.split(separator: ".")
        guard parts.count == 4,
              let a = Int(parts[0]), let b = Int(parts[1]) else { return false }
        // Tailscale uses CGNAT 100.64.0.0/10 (100.64.0.0 - 100.127.255.255)
        return a == 100 && b >= 64 && b <= 127
    }

    static func detectTailscaleIp() -> String? {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let cur = ptr {
            let iface = cur.pointee
            let flags = Int32(iface.ifa_flags)
            let isUp = (flags & IFF_UP) != 0
            let isLoopback = (flags & IFF_LOOPBACK) != 0
            if isUp && !isLoopback, let addrPtr = iface.ifa_addr, addrPtr.pointee.sa_family == UInt8(AF_INET) {
                var hostBuf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addrPtr, socklen_t(addrPtr.pointee.sa_len), &hostBuf, socklen_t(hostBuf.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let ip = String(cString: hostBuf)
                    if isTailscaleIp(ip) {
                        return ip
                    }
                }
            }
            ptr = iface.ifa_next
        }
        return nil
    }

    static func detectPrimaryLanIp() -> String? {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }

        var candidates: [(priority: Int, ip: String)] = []
        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let cur = ptr {
            let iface = cur.pointee
            let flags = Int32(iface.ifa_flags)
            let isUp = (flags & IFF_UP) != 0
            let isLoopback = (flags & IFF_LOOPBACK) != 0
            if isUp && !isLoopback, let addrPtr = iface.ifa_addr, addrPtr.pointee.sa_family == UInt8(AF_INET) {
                let name = String(cString: iface.ifa_name)
                if !name.hasPrefix("utun") && !name.hasPrefix("awdl") && !name.hasPrefix("llw") && !name.hasPrefix("bridge") {
                    var hostBuf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    if getnameinfo(addrPtr, socklen_t(addrPtr.pointee.sa_len), &hostBuf, socklen_t(hostBuf.count), nil, 0, NI_NUMERICHOST) == 0 {
                        let ip = String(cString: hostBuf)
                        if !ip.hasPrefix("169.254.") && !ip.hasPrefix("127.") {
                            let prio = name == "en0" ? 1 : (name == "en1" ? 2 : (name.hasPrefix("en") ? 3 : 4))
                            candidates.append((prio, ip))
                        }
                    }
                }
            }
            ptr = iface.ifa_next
        }
        return candidates.sorted { $0.priority < $1.priority }.first?.ip
    }

    static let cachedTouchIconPng: Data = makeTouchIconPng()

    static func makeTouchIconPng() -> Data {
        let size = 180
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        guard let ctx = CGContext(
            data: nil,
            width: size,
            height: size,
            bitsPerComponent: 8,
            bytesPerRow: size * 4,
            space: colorSpace,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else {
            return Data()
        }

        // Thread-safe CoreGraphics gradient background
        let colors = [
            CGColor(red: 0.04, green: 0.52, blue: 1.0, alpha: 1.0),
            CGColor(red: 0.15, green: 0.39, blue: 0.92, alpha: 1.0)
        ] as CFArray
        if let grad = CGGradient(colorsSpace: colorSpace, colors: colors, locations: [0.0, 1.0]) {
            ctx.drawLinearGradient(grad, start: CGPoint(x: 0, y: CGFloat(size)), end: CGPoint(x: CGFloat(size), y: 0), options: [])
        }

        // White concentric wave arcs + center dot
        ctx.setStrokeColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        ctx.setLineWidth(11)
        ctx.setLineCap(.round)

        let center = CGPoint(x: 90, y: 88)
        ctx.addArc(center: center, radius: 52, startAngle: -0.6, endAngle: CGFloat.pi + 0.6, clockwise: false)
        ctx.strokePath()

        ctx.addArc(center: center, radius: 32, startAngle: -0.6, endAngle: CGFloat.pi + 0.6, clockwise: false)
        ctx.strokePath()

        ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        ctx.fillEllipse(in: CGRect(x: 78, y: 76, width: 24, height: 24))

        guard let cgImg = ctx.makeImage() else { return Data() }
        let rep = NSBitmapImageRep(cgImage: cgImg)
        return rep.representation(using: .png, properties: [:]) ?? Data()
    }
}
