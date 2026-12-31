import Foundation
import AppKit
import CoreGraphics
import CoreMedia
import CoreVideo
import ImageIO
import ScreenCaptureKit
import UniformTypeIdentifiers
import IOKit.pwr_mgt

final class RemoteControlEngine: NSObject, ObservableObject, SCStreamOutput, SCStreamDelegate {
    static let shared = RemoteControlEngine()

    @Published var hasAccessibility: Bool = false
    @Published var hasScreenRecording: Bool = false
    @Published var isCapturing: Bool = false
    @Published var keepAwakeActive: Bool = false
    @Published var lastCaptureError: String? = nil
    @Published var displayCount: Int = 1
    @Published var activeDisplayIndex: Int = 0

    private let captureQueue = DispatchQueue(label: "com.airbridge.mac.capture", qos: .userInitiated)
    private let streamQueue = DispatchQueue(label: "com.airbridge.mac.stream.lifecycle", qos: .userInitiated)
    private let frameLock = NSLock()
    private let frameCond = NSCondition()

    private var stream: SCStream?
    private var currentStreamWidth: Int = 1920
    private var currentQuality: Double = 0.88
    private var currentMotionQuality: Double = 0.50
    private var currentSmartMode: Bool = true
    private var currentUsePng: Bool = false
    private var latestJpeg: Data? = nil
    private var latestMime: String = "image/jpeg"
    private var latestSeq: UInt64 = 0
    private var latestIsSharp: Bool = true
    private var latestScreenW: Int = 1920
    private var latestScreenH: Int = 1080
    private var lastFrameEmitAt: Date = .distantPast
    private var lastSharpCopyAt: Date = .distantPast
    private var activeStreamGen: UInt64 = 0
    private var sharpTimer: DispatchSourceTimer?
    private var lastViewerAccess: Date = .distantPast
    private var isStartingStream = false
    private var captureBlockedByError = false
    private var idleTimer: DispatchSourceTimer?

    private var sleepAssertionId: IOPMAssertionID = 0
    private var isLeftMouseHeld = false

    private override init() {
        super.init()
        refreshPermissions()
        startIdleWatcher()
    }

    // MARK: - Permissions

    func refreshPermissions() {
        DispatchQueue.global(qos: .utility).async {
            let ax = AXIsProcessTrusted()
            let sc = CGPreflightScreenCaptureAccess()
            var count: UInt32 = 0
            CGGetActiveDisplayList(0, nil, &count)
            self.frameLock.lock()
            self.captureBlockedByError = false
            self.frameLock.unlock()
            DispatchQueue.main.async {
                self.hasAccessibility = ax
                if sc { self.hasScreenRecording = true }
                self.displayCount = max(1, Int(count))
            }
        }
    }

    func requestAccessibilityPermission() {
        DispatchQueue.global(qos: .userInitiated).async {
            let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
            _ = AXIsProcessTrustedWithOptions(opts)
        }
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { self.refreshPermissions() }
    }

    func requestScreenRecordingPermission() {
        DispatchQueue.global(qos: .userInitiated).async {
            _ = CGRequestScreenCaptureAccess()
        }
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture") {
            NSWorkspace.shared.open(url)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { self.refreshPermissions() }
    }

    func resetStalePermissions() {
        stopCaptureStream()
        DispatchQueue.global(qos: .userInitiated).async {
            for service in ["ScreenCapture", "Accessibility"] {
                let p = Process()
                p.executableURL = URL(fileURLWithPath: "/usr/bin/tccutil")
                p.arguments = ["reset", service, "com.airbridge.mac"]
                try? p.run()
                let deadline = Date().addingTimeInterval(3.0)
                while p.isRunning && Date() < deadline {
                    Thread.sleep(forTimeInterval: 0.05)
                }
                if p.isRunning { p.terminate() }
            }
            self.frameLock.lock()
            self.captureBlockedByError = false
            self.lastCaptureError = nil
            self.frameLock.unlock()
            self.refreshPermissions()
            DispatchQueue.main.async {
                if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture") {
                    NSWorkspace.shared.open(url)
                }
            }
        }
    }

    // MARK: - Keep Mac Awake (IOPMAssertion)

    func setKeepAwake(_ enabled: Bool) {
        if enabled {
            if sleepAssertionId == 0 {
                let reason = "灵犀隔空 5G 远程控制保持 Mac 在线" as CFString
                let res = IOPMAssertionCreateWithName(
                    kIOPMAssertionTypePreventUserIdleSystemSleep as CFString,
                    IOPMAssertionLevel(kIOPMAssertionLevelOn),
                    reason,
                    &sleepAssertionId
                )
                if res != kIOReturnSuccess {
                    sleepAssertionId = 0
                }
            }
        } else {
            if sleepAssertionId != 0 {
                IOPMAssertionRelease(sleepAssertionId)
                sleepAssertionId = 0
            }
        }
        let active = sleepAssertionId != 0
        DispatchQueue.main.async {
            self.keepAwakeActive = active
        }
    }

    // MARK: - Hardware Screen Capture (ScreenCaptureKit)

    /// Register a new MJPEG stream viewer and evict any stale previous stream immediately!
    func beginNewStreamGeneration() -> UInt64 {
        frameLock.lock()
        activeStreamGen &+= 1
        let gen = activeStreamGen
        frameLock.unlock()
        frameCond.lock()
        frameCond.broadcast()
        frameCond.unlock()
        return gen
    }

    func isStreamGenerationCurrent(_ gen: UInt64) -> Bool {
        frameLock.lock()
        let ok = (gen == activeStreamGen)
        frameLock.unlock()
        return ok
    }

    /// Blocking condition-wait for the next frame (used by persistent low-latency MJPEG push stream!).
    func waitForNextFrame(targetWidth: Int, quality: Double, smartMode: Bool, usePng: Bool, afterSeq: UInt64, streamGen: UInt64? = nil, timeoutSec: Double = 2.0) -> (data: Data?, mime: String, seq: UInt64, w: Int, h: Int, error: String?) {
        let clampedW = max(960, min(3200, targetWidth))
        let clampedQ = max(0.40, min(0.98, quality))

        frameLock.lock()
        if let g = streamGen, g != activeStreamGen {
            frameLock.unlock()
            return (nil, latestMime, latestSeq, latestScreenW, latestScreenH, "superseded")
        }
        lastViewerAccess = Date()
        let blocked = captureBlockedByError
        let cfgChanged = (currentStreamWidth != clampedW) || (abs(currentQuality - clampedQ) > 0.02) || (currentSmartMode != smartMode) || (currentUsePng != usePng)
        let needRestart = !blocked && ((stream == nil && !isStartingStream) || cfgChanged)
        currentQuality = clampedQ
        currentMotionQuality = min(0.54, max(0.40, clampedQ * 0.56))
        currentSmartMode = smartMode
        currentUsePng = usePng
        frameLock.unlock()

        if needRestart {
            startCaptureStream(targetWidth: clampedW, displayIndex: activeDisplayIndex)
        }

        let deadline = Date().addingTimeInterval(timeoutSec)
        frameCond.lock()
        while true {
            frameLock.lock()
            if let g = streamGen, g != activeStreamGen {
                frameLock.unlock()
                frameCond.unlock()
                return (nil, latestMime, latestSeq, latestScreenW, latestScreenH, "superseded")
            }
            lastViewerAccess = Date()
            let seq = latestSeq
            let data = latestJpeg
            let mime = latestMime
            let w = latestScreenW
            let h = latestScreenH
            let err = lastCaptureError
            frameLock.unlock()

            if let err = err, data == nil {
                frameCond.unlock()
                return (nil, mime, seq, w, h, err)
            }
            if let data = data, seq > afterSeq {
                frameCond.unlock()
                return (data, mime, seq, w, h, nil)
            }
            if Date() >= deadline {
                frameCond.unlock()
                return (nil, mime, seq, w, h, nil)
            }
            frameCond.wait(until: min(deadline, Date().addingTimeInterval(0.35)))
        }
    }

    func fetchLatestFrame(targetWidth: Int, quality: Double, usePng: Bool, sinceSeq: UInt64) -> (data: Data?, mime: String, seq: UInt64, w: Int, h: Int, error: String?) {
        return waitForNextFrame(targetWidth: targetWidth, quality: quality, smartMode: false, usePng: usePng, afterSeq: sinceSeq, timeoutSec: 1.4)
    }

    func retryCaptureAfterWake() {
        frameLock.lock()
        captureBlockedByError = false
        lastCaptureError = nil
        latestJpeg = nil
        let w = currentStreamWidth
        frameLock.unlock()
        stopCaptureStream()
        startCaptureStream(targetWidth: w, displayIndex: activeDisplayIndex)
        frameCond.lock()
        frameCond.broadcast()
        frameCond.unlock()
    }

    /// Pure CPU/ImageIO pixel-buffer -> CGImage copy (100% zero Metal / zero CIContext / zero GPU deadlock!).
    private func makeCGImageCopy(from pixelBuffer: CVPixelBuffer) -> CGImage? {
        CVPixelBufferLockBaseAddress(pixelBuffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pixelBuffer, .readOnly) }

        guard let base = CVPixelBufferGetBaseAddress(pixelBuffer) else { return nil }
        let width = CVPixelBufferGetWidth(pixelBuffer)
        let height = CVPixelBufferGetHeight(pixelBuffer)
        let bytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer)
        guard width > 0, height > 0, bytesPerRow >= width * 4 else { return nil }

        // Copy raw BGRA bytes into an owned Data so CGImage is 100% detached from ScreenCaptureKit's IOSurface pool!
        let byteCount = bytesPerRow * height
        let copied = Data(bytes: base, count: byteCount)
        guard let provider = CGDataProvider(data: copied as CFData) else { return nil }

        let colorSpace = CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        return CGImage(
            width: width,
            height: height,
            bitsPerComponent: 8,
            bitsPerPixel: 32,
            bytesPerRow: bytesPerRow,
            space: colorSpace,
            bitmapInfo: CGBitmapInfo(rawValue: bitmapInfo),
            provider: provider,
            decode: nil,
            shouldInterpolate: false,
            intent: .defaultIntent
        )
    }

    /// Encode CGImage to JPEG/PNG via Apple ImageIO (pure hardware/CPU codec, zero Metal shader cache!).
    private func encodeCGImage(_ cgImage: CGImage, quality: Double, usePng: Bool) -> (data: Data, mime: String)? {
        let out = NSMutableData()
        let utType = (usePng ? UTType.png.identifier : UTType.jpeg.identifier) as CFString
        guard let dest = CGImageDestinationCreateWithData(out, utType, 1, nil) else { return nil }
        if usePng {
            CGImageDestinationAddImage(dest, cgImage, nil)
        } else {
            let opts: [CFString: Any] = [
                kCGImageDestinationLossyCompressionQuality: quality
            ]
            CGImageDestinationAddImage(dest, cgImage, opts as CFDictionary)
        }
        guard CGImageDestinationFinalize(dest) else { return nil }
        return (out as Data, usePng ? "image/png" : "image/jpeg")
    }

    func switchDisplay(index: Int) {
        let clamped = max(0, min(max(0, displayCount - 1), index))
        DispatchQueue.main.async { self.activeDisplayIndex = clamped }
        frameLock.lock()
        let w = currentStreamWidth
        let wasRunning = stream != nil
        frameLock.unlock()
        if wasRunning {
            stopCaptureStream()
            startCaptureStream(targetWidth: w, displayIndex: clamped)
        }
    }

    private func startCaptureStream(targetWidth: Int, displayIndex: Int) {
        streamQueue.async { [weak self] in
            guard let self = self else { return }
            self.frameLock.lock()
            if self.isStartingStream {
                self.frameLock.unlock()
                return
            }
            self.isStartingStream = true
            self.currentStreamWidth = targetWidth
            self.lastCaptureError = nil
            let oldStream = self.stream
            self.stream = nil
            self.frameLock.unlock()

            // Wait strictly for any previous SCStream to stop BEFORE creating a new one so macOS WindowServer never overlaps two streams!
            if let old = oldStream {
                let stopSem = DispatchSemaphore(value: 0)
                old.stopCapture { _ in stopSem.signal() }
                _ = stopSem.wait(timeout: .now() + 2.0)
            }

            SCShareableContent.getExcludingDesktopWindows(false, onScreenWindowsOnly: true) { [weak self] content, error in
                guard let self = self else { return }
                if let error = error {
                    self.frameLock.lock()
                    self.isStartingStream = false
                    self.captureBlockedByError = true
                    self.lastCaptureError = "录屏启动受限（已自动暂停重试防弹窗）：请确认 Mac 已勾选「屏幕录制」并重启过 App，然后点下方「唤醒并重连画面」。(\(error.localizedDescription))"
                    self.frameLock.unlock()
                    self.frameCond.lock()
                    self.frameCond.broadcast()
                    self.frameCond.unlock()
                    DispatchQueue.main.async { self.hasScreenRecording = false }
                    return
                }

                guard let displays = content?.displays, !displays.isEmpty else {
                    self.frameLock.lock()
                    self.isStartingStream = false
                    self.lastCaptureError = "未检测到可用显示器（若 Mac mini 息屏，请先点「唤醒并重连画面」）"
                    self.frameLock.unlock()
                    return
                }

                let idx = min(max(0, displayIndex), displays.count - 1)
                let display = displays[idx]
                DispatchQueue.main.async {
                    self.displayCount = displays.count
                    self.activeDisplayIndex = idx
                    self.hasScreenRecording = true
                }

                let aspect = Double(display.height) / max(1.0, Double(display.width))
                let physicalW: Int = {
                    if let mode = CGDisplayCopyDisplayMode(display.displayID) {
                        return max(display.width, mode.pixelWidth)
                    }
                    return display.width * 2
                }()
                let outW = min(targetWidth, max(1280, physicalW)) & ~1
                let outH = max(360, Int((Double(outW) * aspect).rounded()) & ~1)

                let filter = SCContentFilter(display: display, excludingWindows: [])
                let cfg = SCStreamConfiguration()
                cfg.width = outW
                cfg.height = outH
                cfg.scalesToFit = true
                cfg.colorSpaceName = CGColorSpace.sRGB
                cfg.minimumFrameInterval = CMTime(value: 1, timescale: 20)
                cfg.queueDepth = 3
                cfg.showsCursor = true
                cfg.pixelFormat = kCVPixelFormatType_32BGRA

                let newStream = SCStream(filter: filter, configuration: cfg, delegate: self)
                do {
                    try newStream.addStreamOutput(self, type: .screen, sampleHandlerQueue: self.captureQueue)
                } catch {
                    self.frameLock.lock()
                    self.isStartingStream = false
                    self.lastCaptureError = "初始化屏幕流失败：\(error.localizedDescription)"
                    self.frameLock.unlock()
                    return
                }

                newStream.startCapture { err in
                    self.frameLock.lock()
                    self.isStartingStream = false
                    if let err = err {
                        self.captureBlockedByError = true
                        self.lastCaptureError = "启动录屏失败：\(err.localizedDescription)"
                        self.stream = nil
                    } else {
                        self.stream = newStream
                        self.lastCaptureError = nil
                        self.captureBlockedByError = false
                    }
                    self.frameLock.unlock()
                    self.frameCond.lock()
                    self.frameCond.broadcast()
                    self.frameCond.unlock()
                    DispatchQueue.main.async {
                        self.isCapturing = (err == nil)
                    }
                }
            }
        }
    }

    func stopCaptureStream() {
        captureQueue.async { [weak self] in
            self?.cancelSharpFollowup()
        }
        streamQueue.async { [weak self] in
            guard let self = self else { return }
            self.frameLock.lock()
            let active = self.stream
            self.stream = nil
            self.isStartingStream = false
            self.frameLock.unlock()

            active?.stopCapture { _ in }
            self.frameCond.lock()
            self.frameCond.broadcast()
            self.frameCond.unlock()
            DispatchQueue.main.async {
                self.isCapturing = false
            }
        }
    }

    private func startIdleWatcher() {
        let t = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        t.schedule(deadline: .now() + 3, repeating: 3)
        t.setEventHandler { [weak self] in
            guard let self = self else { return }
            self.frameLock.lock()
            let active = self.stream != nil
            let elapsed = Date().timeIntervalSince(self.lastViewerAccess)
            self.frameLock.unlock()
            if active && elapsed > 8.0 {
                self.stopCaptureStream()
            }
        }
        t.resume()
        idleTimer = t
    }

    // MARK: - SCStreamOutput

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        // CRITICAL: Drain Obj-C autorelease pool EVERY frame so CIImage / Metal / IOSurface memory NEVER leaks!
        autoreleasepool {
            guard type == .screen,
                  CMSampleBufferIsValid(sampleBuffer),
                  let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }

            let width = CVPixelBufferGetWidth(pixelBuffer)
            let height = CVPixelBufferGetHeight(pixelBuffer)
            let now = Date()

            frameLock.lock()
            let sharpQ = currentQuality
            let motionQ = currentMotionQuality
            let smart = currentSmartMode
            let usePng = currentUsePng
            let dt = now.timeIntervalSince(lastFrameEmitAt)
            lastFrameEmitAt = now
            let shouldSnapshotForFollowup = now.timeIntervalSince(lastSharpCopyAt) >= 0.35
            if shouldSnapshotForFollowup { lastSharpCopyAt = now }
            frameLock.unlock()

            // Smart Motion/Still Dual-Stage Encoding (100% ImageIO, ZERO Metal!):
            let isRapidMotion = smart && (dt < 0.30)
            let chosenQ = isRapidMotion ? motionQ : sharpQ
            let chosenPng = isRapidMotion ? false : usePng

            guard let cgImg = makeCGImageCopy(from: pixelBuffer),
                  let encoded = encodeCGImage(cgImg, quality: chosenQ, usePng: chosenPng) else { return }

            frameLock.lock()
            latestJpeg = encoded.data
            latestMime = encoded.mime
            latestSeq &+= 1
            latestIsSharp = !isRapidMotion
            latestScreenW = width
            latestScreenH = height
            lastCaptureError = nil
            captureBlockedByError = false
            frameLock.unlock()

            frameCond.lock()
            frameCond.broadcast()
            frameCond.unlock()

            // Schedule deferred sharp keyframe using the already-detached CGImage (zero extra GPU work!)
            if isRapidMotion {
                if shouldSnapshotForFollowup {
                    scheduleSharpFollowup(cgImage: cgImg, quality: sharpQ, usePng: usePng, width: width, height: height)
                }
            } else {
                cancelSharpFollowup()
            }
        }
    }

    private func cancelSharpFollowup() {
        sharpTimer?.cancel()
        sharpTimer = nil
    }

    private func scheduleSharpFollowup(cgImage: CGImage?, quality: Double, usePng: Bool, width: Int, height: Int) {
        cancelSharpFollowup()
        guard let cg = cgImage else { return }
        let t = DispatchSource.makeTimerSource(queue: captureQueue)
        t.schedule(deadline: .now() + 0.42)
        t.setEventHandler { [weak self] in
            autoreleasepool {
                guard let self = self else { return }
                self.sharpTimer = nil
                guard let encoded = self.encodeCGImage(cg, quality: quality, usePng: usePng) else { return }
                self.frameLock.lock()
                if !self.latestIsSharp {
                    self.latestJpeg = encoded.data
                    self.latestMime = encoded.mime
                    self.latestSeq &+= 1
                    self.latestIsSharp = true
                    self.latestScreenW = width
                    self.latestScreenH = height
                }
                self.frameLock.unlock()
                self.frameCond.lock()
                self.frameCond.broadcast()
                self.frameCond.unlock()
            }
        }
        t.resume()
        sharpTimer = t
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        frameLock.lock()
        self.stream = nil
        self.isStartingStream = false
        self.lastCaptureError = "屏幕捕获已中断：\(error.localizedDescription)"
        self.frameLock.unlock()
        frameCond.lock()
        frameCond.broadcast()
        frameCond.unlock()
        DispatchQueue.main.async { self.isCapturing = false }
    }

    // MARK: - Display Coordinates Helper

    private func activeDisplayBounds() -> CGRect {
        var ids = [CGDirectDisplayID](repeating: 0, count: 8)
        var count: UInt32 = 0
        if CGGetActiveDisplayList(8, &ids, &count) == .success && count > 0 {
            let idx = min(max(0, activeDisplayIndex), Int(count) - 1)
            return CGDisplayBounds(ids[idx])
        }
        return CGDisplayBounds(CGMainDisplayID())
    }

    private func pointFromNormalized(nx: Double, ny: Double) -> CGPoint {
        let b = activeDisplayBounds()
        let cx = max(0.0, min(1.0, nx))
        let cy = max(0.0, min(1.0, ny))
        return CGPoint(x: b.origin.x + b.width * cx, y: b.origin.y + b.height * cy)
    }

    private func currentCursorPoint() -> CGPoint {
        if let loc = CGEvent(source: nil)?.location {
            return loc
        }
        let b = activeDisplayBounds()
        return CGPoint(x: b.midX, y: b.midY)
    }

    // MARK: - Input Injection (Mouse / Trackpad / Keyboard / System)

    func handleInputCommand(_ obj: [String: Any]) -> (ok: Bool, message: String) {
        guard let type = obj["type"] as? String else {
            return (false, "缺少操作类型")
        }

        switch type {
        case "move":
            guard let nx = (obj["nx"] as? NSNumber)?.doubleValue,
                  let ny = (obj["ny"] as? NSNumber)?.doubleValue else { return (false, "坐标无效") }
            let pt = pointFromNormalized(nx: nx, ny: ny)
            let evType: CGEventType = isLeftMouseHeld ? .leftMouseDragged : .mouseMoved
            CGEvent(mouseEventSource: nil, mouseType: evType, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
            return (true, "ok")

        case "move_rel":
            let dx = (obj["dx"] as? NSNumber)?.doubleValue ?? 0
            let dy = (obj["dy"] as? NSNumber)?.doubleValue ?? 0
            let cur = currentCursorPoint()
            let b = activeDisplayBounds()
            let next = CGPoint(
                x: max(b.minX, min(b.maxX - 1, cur.x + dx)),
                y: max(b.minY, min(b.maxY - 1, cur.y + dy))
            )
            let evType: CGEventType = isLeftMouseHeld ? .leftMouseDragged : .mouseMoved
            CGEvent(mouseEventSource: nil, mouseType: evType, mouseCursorPosition: next, mouseButton: .left)?.post(tap: .cghidEventTap)
            return (true, "ok")

        case "click":
            let btnStr = (obj["button"] as? String) ?? "left"
            let count = max(1, min(3, (obj["count"] as? NSNumber)?.intValue ?? 1))
            let pt: CGPoint
            if let nx = (obj["nx"] as? NSNumber)?.doubleValue,
               let ny = (obj["ny"] as? NSNumber)?.doubleValue {
                pt = pointFromNormalized(nx: nx, ny: ny)
            } else {
                pt = currentCursorPoint()
            }
            let isRight = btnStr == "right"
            let downType: CGEventType = isRight ? .rightMouseDown : .leftMouseDown
            let upType: CGEventType = isRight ? .rightMouseUp : .leftMouseUp
            let mouseBtn: CGMouseButton = isRight ? .right : .left

            CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: pt, mouseButton: mouseBtn)?.post(tap: .cghidEventTap)
            for i in 1...count {
                if let down = CGEvent(mouseEventSource: nil, mouseType: downType, mouseCursorPosition: pt, mouseButton: mouseBtn),
                   let up = CGEvent(mouseEventSource: nil, mouseType: upType, mouseCursorPosition: pt, mouseButton: mouseBtn) {
                    down.setIntegerValueField(.mouseEventClickState, value: Int64(i))
                    up.setIntegerValueField(.mouseEventClickState, value: Int64(i))
                    down.post(tap: .cghidEventTap)
                    usleep(18_000)
                    up.post(tap: .cghidEventTap)
                    if i < count { usleep(35_000) }
                }
            }
            return (true, "ok")

        case "down":
            let btnStr = (obj["button"] as? String) ?? "left"
            let isRight = btnStr == "right"
            let pt: CGPoint
            if let nx = (obj["nx"] as? NSNumber)?.doubleValue,
               let ny = (obj["ny"] as? NSNumber)?.doubleValue {
                pt = pointFromNormalized(nx: nx, ny: ny)
            } else {
                pt = currentCursorPoint()
            }
            if !isRight { isLeftMouseHeld = true }
            CGEvent(mouseEventSource: nil, mouseType: isRight ? .rightMouseDown : .leftMouseDown, mouseCursorPosition: pt, mouseButton: isRight ? .right : .left)?.post(tap: .cghidEventTap)
            return (true, "ok")

        case "up":
            let btnStr = (obj["button"] as? String) ?? "left"
            let isRight = btnStr == "right"
            let pt: CGPoint
            if let nx = (obj["nx"] as? NSNumber)?.doubleValue,
               let ny = (obj["ny"] as? NSNumber)?.doubleValue {
                pt = pointFromNormalized(nx: nx, ny: ny)
            } else {
                pt = currentCursorPoint()
            }
            if !isRight { isLeftMouseHeld = false }
            CGEvent(mouseEventSource: nil, mouseType: isRight ? .rightMouseUp : .leftMouseUp, mouseCursorPosition: pt, mouseButton: isRight ? .right : .left)?.post(tap: .cghidEventTap)
            return (true, "ok")

        case "scroll":
            let dx = Int32((obj["dx"] as? NSNumber)?.doubleValue ?? 0)
            let dy = Int32((obj["dy"] as? NSNumber)?.doubleValue ?? 0)
            if let ev = CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 2, wheel1: dy, wheel2: dx, wheel3: 0) {
                ev.post(tap: .cghidEventTap)
            }
            return (true, "ok")

        case "text":
            let text = (obj["text"] as? String) ?? ""
            guard !text.isEmpty else { return (false, "文本为空") }
            injectUnicodeText(text)
            return (true, "已输入")

        case "key":
            let key = ((obj["key"] as? String) ?? "").lowercased()
            let mods = (obj["mods"] as? [String]) ?? []
            guard let code = Self.keyCodeMap[key] else {
                return (false, "不支持的按键：\(key)")
            }
            postKey(code: code, mods: mods)
            return (true, "ok")

        case "volume":
            let level = max(0, min(100, (obj["level"] as? NSNumber)?.intValue ?? 50))
            runOsascript("set volume output volume \(level)")
            return (true, "音量已设为 \(level)%")

        case "mute":
            runOsascript("set volume output muted not (output muted of (get volume settings))")
            return (true, "已切换静音")

        case "media":
            let action = (obj["action"] as? String) ?? "play"
            handleMediaAction(action)
            return (true, "ok")

        case "wake":
            wakeMacScreen()
            retryCaptureAfterWake()
            return (true, "已唤醒 Mac 并重新连接画面")

        case "lock":
            // Ctrl + Cmd + Q locks macOS screen reliably on all modern macOS versions
            postKey(code: 12, mods: ["cmd", "ctrl"])
            return (true, "已锁定 Mac 屏幕")

        case "sleep_display":
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/pmset")
            p.arguments = ["displaysleepnow"]
            try? p.run()
            return (true, "已关闭显示器")

        case "keep_awake":
            let enabled = (obj["enabled"] as? Bool) ?? false
            setKeepAwake(enabled)
            var s = AppStore.shared.settings
            s.keepMacAwake = enabled
            AppStore.shared.saveSettings(s)
            return (true, enabled ? "已开启防休眠" : "已关闭防休眠")

        case "switch_display":
            let idx = (obj["index"] as? NSNumber)?.intValue ?? 0
            switchDisplay(index: idx)
            return (true, "已切换屏幕")

        case "open_app":
            let appName = (obj["name"] as? String) ?? ""
            let allowed: [String: String] = [
                "Finder": "Finder",
                "Safari": "Safari",
                "Chrome": "Google Chrome",
                "Terminal": "Terminal",
                "WeChat": "WeChat",
                "Music": "Music",
                "ActivityMonitor": "Activity Monitor",
                "Settings": "System Settings"
            ]
            guard let target = allowed[appName] else { return (false, "未允许的应用") }
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/open")
            p.arguments = ["-a", target]
            try? p.run()
            return (true, "已打开 \(target)")

        default:
            return (false, "未知指令：\(type)")
        }
    }

    func getSystemInfoJson() -> String {
        refreshPermissions()
        let volInfo = readVolumeSettings()
        let b = activeDisplayBounds()
        let errStr = lastCaptureError.map { "\"\(AppStore.escapeJson($0))\"" } ?? "null"
        return """
        {"ok":true,"deviceName":"\(AppStore.escapeJson(AppStore.shared.settings.deviceName))","volume":\(volInfo.volume),"muted":\(volInfo.muted ? "true" : "false"),"screenW":\(Int(b.width)),"screenH":\(Int(b.height)),"displayCount":\(displayCount),"displayIndex":\(activeDisplayIndex),"hasAccessibility":\(AXIsProcessTrusted() ? "true" : "false"),"hasScreenRecording":\(CGPreflightScreenCaptureAccess() ? "true" : "false"),"keepAwake":\(keepAwakeActive ? "true" : "false"),"captureError":\(errStr)}
        """
    }

    private func injectUnicodeText(_ text: String) {
        // Save current clipboard, paste via Cmd+V (works 100% for Chinese & emojis in every macOS app), then restore
        DispatchQueue.main.async {
            let pb = NSPasteboard.general
            let previous = pb.string(forType: .string)
            pb.clearContents()
            pb.setString(text, forType: .string)
            let changeCount = pb.changeCount

            DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + 0.04) {
                self.postKey(code: 9, mods: ["cmd"]) // Cmd + V
                if let prev = previous {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) {
                        if pb.changeCount == changeCount {
                            pb.clearContents()
                            pb.setString(prev, forType: .string)
                        }
                    }
                }
            }
        }
    }

    private func postKey(code: CGKeyCode, mods: [String]) {
        var flags: CGEventFlags = []
        for m in mods {
            switch m.lowercased() {
            case "cmd", "command", "meta": flags.insert(.maskCommand)
            case "ctrl", "control": flags.insert(.maskControl)
            case "alt", "option": flags.insert(.maskAlternate)
            case "shift": flags.insert(.maskShift)
            default: break
            }
        }
        if let down = CGEvent(keyboardEventSource: nil, virtualKey: code, keyDown: true),
           let up = CGEvent(keyboardEventSource: nil, virtualKey: code, keyDown: false) {
            down.flags = flags
            up.flags = flags
            down.post(tap: .cghidEventTap)
            usleep(18_000)
            up.post(tap: .cghidEventTap)
        }
    }

    private func wakeMacScreen() {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/caffeinate")
        p.arguments = ["-u", "-t", "2"]
        try? p.run()
        let cur = currentCursorPoint()
        CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: CGPoint(x: cur.x + 2, y: cur.y), mouseButton: .left)?.post(tap: .cghidEventTap)
        usleep(20_000)
        CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: cur, mouseButton: .left)?.post(tap: .cghidEventTap)
    }

    private func handleMediaAction(_ action: String) {
        switch action {
        case "volup":
            runOsascript("set volume output volume ((output volume of (get volume settings)) + 8)")
        case "voldown":
            runOsascript("set volume output volume ((output volume of (get volume settings)) - 8)")
        case "play":
            // Try Music / Spotify first, fallback to Space key for browser video players
            let script = """
            if application "Music" is running then
                tell application "Music" to playpause
            else if application "Spotify" is running then
                tell application "Spotify" to playpause
            else
                return "fallback"
            end if
            """
            let out = runOsascriptCapture(script)
            if out.contains("fallback") {
                postKey(code: 49, mods: []) // Space
            }
        case "next":
            let script = """
            if application "Music" is running then
                tell application "Music" to next track
            else if application "Spotify" is running then
                tell application "Spotify" to next track
            end if
            """
            runOsascript(script)
        case "prev":
            let script = """
            if application "Music" is running then
                tell application "Music" to previous track
            else if application "Spotify" is running then
                tell application "Spotify" to previous track
            end if
            """
            runOsascript(script)
        default:
            break
        }
    }

    private func readVolumeSettings() -> (volume: Int, muted: Bool) {
        let out = runOsascriptCapture("set s to get volume settings\nreturn (output volume of s as string) & \",\" & (output muted of s as string)")
        let parts = out.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ",")
        let vol = parts.first.flatMap { Int($0.trimmingCharacters(in: .whitespaces)) } ?? 50
        let muted = parts.count > 1 && parts[1].trimmingCharacters(in: .whitespaces).lowercased() == "true"
        return (vol, muted)
    }

    private func runOsascript(_ script: String) {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/osascript")
        p.arguments = ["-e", script]
        try? p.run()
    }

    private func runOsascriptCapture(_ script: String) -> String {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/osascript")
        p.arguments = ["-e", script]
        let pipe = Pipe()
        p.standardOutput = pipe
        p.standardError = Pipe()
        do {
            try p.run()
            let deadline = Date().addingTimeInterval(1.5)
            while p.isRunning && Date() < deadline {
                Thread.sleep(forTimeInterval: 0.03)
            }
            if p.isRunning {
                p.terminate()
                return ""
            }
            let data = pipe.fileHandleForReading.readDataToEndOfFile()
            return String(data: data, encoding: .utf8) ?? ""
        } catch {
            return ""
        }
    }

    private static let keyCodeMap: [String: CGKeyCode] = [
        "a": 0, "s": 1, "d": 2, "f": 3, "h": 4, "g": 5, "z": 6, "x": 7, "c": 8, "v": 9,
        "b": 11, "q": 12, "w": 13, "e": 14, "r": 15, "y": 16, "t": 17,
        "1": 18, "2": 19, "3": 20, "4": 21, "6": 22, "5": 23, "=": 24, "9": 25, "7": 26,
        "-": 27, "8": 28, "0": 29, "]": 30, "o": 31, "u": 32, "[": 33, "i": 34, "p": 35,
        "enter": 36, "return": 36, "l": 37, "j": 38, "'": 39, "k": 40, ";": 41, "\\": 42,
        ",": 43, "/": 44, "n": 45, "m": 46, ".": 47, "tab": 48, "space": 49, "`": 50,
        "backspace": 51, "escape": 53, "esc": 53,
        "f1": 122, "f2": 120, "f3": 99, "f4": 118, "f5": 96, "f6": 97,
        "f7": 98, "f8": 100, "f9": 101, "f10": 109, "f11": 103, "f12": 111,
        "delete": 117, "home": 115, "end": 119, "pageup": 116, "pagedown": 121,
        "left": 123, "right": 124, "down": 125, "up": 126
    ]
}
