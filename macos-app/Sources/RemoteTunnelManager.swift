import Foundation

final class RemoteTunnelManager: ObservableObject {
    static let shared = RemoteTunnelManager()

    @Published var isRunning: Bool = false
    @Published var isStarting: Bool = false
    @Published var publicUrl: String? = nil
    @Published var statusText: String = "未开启（仅局域网访问）"
    @Published var cloudflaredPath: String? = nil
    @Published var recentLog: String = ""
    @Published var isInstallingBinary: Bool = false

    private var process: Process?
    private let lock = NSLock()
    private let localBinDir: URL

    var publicRemoteUrl: String? {
        guard let base = publicUrl, !base.isEmpty else { return nil }
        return "\(base)/remote"
    }

    private init() {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            .appendingPathComponent("AirBridge/bin", isDirectory: true)
        try? FileManager.default.createDirectory(at: appSupport, withIntermediateDirectories: true)
        self.localBinDir = appSupport
        refreshBinaryDetection()
    }

    func refreshBinaryDetection() {
        let found = Self.findCloudflared(localBinDir: localBinDir)
        DispatchQueue.main.async {
            self.cloudflaredPath = found
        }
    }

    static func findCloudflared(localBinDir: URL) -> String? {
        let candidates = [
            localBinDir.appendingPathComponent("cloudflared").path,
            "/opt/homebrew/bin/cloudflared",
            "/usr/local/bin/cloudflared",
            "/usr/bin/cloudflared"
        ]
        for path in candidates {
            if FileManager.default.isExecutableFile(atPath: path) {
                return path
            }
        }
        return nil
    }

    /// One-click install of official Cloudflare Tunnel binary (uses Homebrew if available, or official GitHub release)
    func installCloudflared(completion: @escaping (Bool, String) -> Void) {
        DispatchQueue.main.async {
            self.isInstallingBinary = true
            self.statusText = "正在安装 5G 穿透组件 (cloudflared)..."
        }
        DispatchQueue.global(qos: .userInitiated).async {
            let brewPath = FileManager.default.isExecutableFile(atPath: "/opt/homebrew/bin/brew")
                ? "/opt/homebrew/bin/brew"
                : (FileManager.default.isExecutableFile(atPath: "/usr/local/bin/brew") ? "/usr/local/bin/brew" : nil)

            var success = false
            var message = ""

            if let brew = brewPath {
                let p = Process()
                p.executableURL = URL(fileURLWithPath: brew)
                p.arguments = ["install", "cloudflared"]
                let pipe = Pipe()
                p.standardOutput = pipe
                p.standardError = pipe
                do {
                    try p.run()
                    p.waitUntilExit()
                    success = (p.terminationStatus == 0)
                    let out = String(data: pipe.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
                    message = success ? "cloudflared 安装成功！" : "安装失败：\(out.suffix(180))"
                } catch {
                    message = "调用 brew 失败：\(error.localizedDescription)"
                }
            } else {
                // Direct official arm64 download into ~/Library/Application Support/AirBridge/bin/cloudflared
                let destTgz = self.localBinDir.appendingPathComponent("cloudflared.tgz")
                let dl = Process()
                dl.executableURL = URL(fileURLWithPath: "/usr/bin/curl")
                dl.arguments = ["-fL", "--connect-timeout", "20", "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-darwin-arm64.tgz", "-o", destTgz.path]
                do {
                    try dl.run()
                    dl.waitUntilExit()
                    if dl.terminationStatus == 0 {
                        let tar = Process()
                        tar.executableURL = URL(fileURLWithPath: "/usr/bin/tar")
                        tar.arguments = ["-xzf", destTgz.path, "-C", self.localBinDir.path]
                        try tar.run()
                        tar.waitUntilExit()
                        try? FileManager.default.removeItem(at: destTgz)
                        let binPath = self.localBinDir.appendingPathComponent("cloudflared").path
                        try? FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: binPath)
                        success = FileManager.default.isExecutableFile(atPath: binPath)
                        message = success ? "cloudflared 下载安装成功！" : "解压失败，请手动运行 brew install cloudflared"
                    } else {
                        message = "网络下载失败，请确认可访问 GitHub 或在终端执行 brew install cloudflared"
                    }
                } catch {
                    message = "下载异常：\(error.localizedDescription)"
                }
            }

            let found = Self.findCloudflared(localBinDir: self.localBinDir)
            DispatchQueue.main.async {
                self.isInstallingBinary = false
                self.cloudflaredPath = found
                self.statusText = found != nil ? "组件已就绪，点击开启 5G 外网通道" : message
                completion(found != nil, message)
            }
        }
    }

    func start(localPort: Int, customToken: String = "") {
        stop()

        guard let bin = Self.findCloudflared(localBinDir: localBinDir) else {
            DispatchQueue.main.async {
                self.cloudflaredPath = nil
                self.statusText = "尚未安装 cloudflared 穿透组件，请先点击一键安装"
            }
            return
        }

        let trimmedToken = customToken.trimmingCharacters(in: .whitespacesAndNewlines)
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: bin)
        if !trimmedToken.isEmpty {
            proc.arguments = ["tunnel", "--no-autoupdate", "run", "--token", trimmedToken]
        } else {
            proc.arguments = ["tunnel", "--no-autoupdate", "--protocol", "http2", "--url", "http://127.0.0.1:\(localPort)"]
        }

        let pipe = Pipe()
        proc.standardOutput = pipe
        proc.standardError = pipe

        lock.lock()
        self.process = proc
        lock.unlock()

        DispatchQueue.main.async {
            self.cloudflaredPath = bin
            self.isStarting = true
            self.isRunning = true
            self.publicUrl = nil
            self.recentLog = ""
            self.statusText = trimmedToken.isEmpty
                ? "正在向 Cloudflare 申请 5G 加密 HTTPS 隧道（约 3~8 秒）..."
                : "正在连接自定义固定隧道..."
        }

        let urlRegex = try? NSRegularExpression(pattern: "https://[a-zA-Z0-9-]+\\.trycloudflare\\.com")

        pipe.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let data = handle.availableData
            if data.isEmpty {
                // Must clear handler on EOF or GCD will spin at 100% CPU!
                handle.readabilityHandler = nil
                return
            }
            guard let chunk = String(data: data, encoding: .utf8), let self = self else { return }

            var matchedUrl: String? = nil
            if let regex = urlRegex {
                let ns = chunk as NSString
                if let m = regex.firstMatch(in: chunk, range: NSRange(location: 0, length: ns.length)) {
                    matchedUrl = ns.substring(with: m.range)
                }
            }

            DispatchQueue.main.async {
                let combined = (self.recentLog + chunk)
                self.recentLog = String(combined.suffix(1200))
                if let url = matchedUrl, self.publicUrl == nil {
                    self.publicUrl = url
                    self.isStarting = false
                    self.statusText = "5G 外网通道已就绪 · 全程 HTTPS + 6位 PIN 加密保护"
                } else if !trimmedToken.isEmpty && chunk.lowercased().contains("registered tunnel connection") {
                    self.isStarting = false
                    self.statusText = "自定义固定隧道已连上！"
                }
            }
        }

        proc.terminationHandler = { [weak self] p in
            pipe.fileHandleForReading.readabilityHandler = nil
            guard let self = self else { return }
            self.lock.lock()
            let wasCurrent = (self.process === p)
            if wasCurrent { self.process = nil }
            self.lock.unlock()
            guard wasCurrent else { return }
            DispatchQueue.main.async {
                self.isRunning = false
                self.isStarting = false
                self.publicUrl = nil
                self.statusText = p.terminationStatus == 0 ? "5G 外网通道已关闭" : "隧道已退出（代码 \(p.terminationStatus)），可重新开启"
            }
        }

        do {
            try proc.run()
        } catch {
            pipe.fileHandleForReading.readabilityHandler = nil
            lock.lock()
            self.process = nil
            lock.unlock()
            DispatchQueue.main.async {
                self.isRunning = false
                self.isStarting = false
                self.statusText = "启动隧道失败：\(error.localizedDescription)"
            }
        }
    }

    func stop() {
        lock.lock()
        let proc = self.process
        self.process = nil
        lock.unlock()

        if let p = proc, p.isRunning {
            p.terminate()
        }
        DispatchQueue.main.async {
            self.isRunning = false
            self.isStarting = false
            self.publicUrl = nil
            self.statusText = "未开启（仅局域网访问）"
        }
    }
}
