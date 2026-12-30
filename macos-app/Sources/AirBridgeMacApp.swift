import SwiftUI
import AppKit

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var statusItem: NSStatusItem?

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        setupMenuBar()
        NetworkEngine.shared.start()
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        // Keep running silently in the Menu Bar so phones can always send files/URLs to Mac!
        return false
    }

    func applicationWillTerminate(_ notification: Notification) {
        RemoteTunnelManager.shared.stop()
        RemoteControlEngine.shared.setKeepAwake(false)
        NetworkEngine.shared.stop()
    }

    private func setupMenuBar() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        if let btn = item.button {
            btn.image = NSImage(systemSymbolName: "antenna.radiowaves.left.and.right", accessibilityDescription: "灵犀隔空")
        }

        let menu = NSMenu()
        menu.addItem(withTitle: "打开灵犀隔空主窗口", action: #selector(openMainWindow), keyEquivalent: "o")
        menu.addItem(withTitle: "复制 Mac 局域网直连地址", action: #selector(copyAddress), keyEquivalent: "c")
        menu.addItem(withTitle: "打开接收文件夹 (下载/AirBridge)", action: #selector(openDownloads), keyEquivalent: "d")
        menu.addItem(NSMenuItem.separator())
        menu.addItem(withTitle: "退出灵犀隔空", action: #selector(quitApp), keyEquivalent: "q")
        item.menu = menu
        statusItem = item
    }

    @objc private func openMainWindow() {
        NSApp.activate(ignoringOtherApps: true)
        if let win = NSApp.windows.first {
            win.makeKeyAndOrderFront(nil)
        }
    }

    @objc private func copyAddress() {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(AppStore.shared.bestUrl, forType: .string)
        NetworkEngine.shared.notifyUser(title: "灵犀隔空", body: "已复制直连地址：\(AppStore.shared.bestUrl)")
    }

    @objc private func openDownloads() {
        NSWorkspace.shared.open(AppStore.shared.downloadsDir)
    }

    @objc private func quitApp() {
        NetworkEngine.shared.stop()
        NSApp.terminate(nil)
    }
}

@main
struct AirBridgeMacApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) var appDelegate

    var body: some Scene {
        WindowGroup("灵犀隔空 · AirBridge") {
            ContentView()
        }
        .windowResizability(.contentMinSize)
    }
}
