import SwiftUI
import AppKit
import CoreImage
import UniformTypeIdentifiers

enum MacTab: String, CaseIterable, Identifiable {
    case transfer = "隔空传输"
    case remote = "远程控制"
    case history = "传输记录"
    case settings = "联络人与设置"
    var id: String { rawValue }
    var icon: String {
        switch self {
        case .transfer: return "antenna.radiowaves.left.and.right"
        case .remote: return "display.and.arrow.down"
        case .history: return "clock.arrow.circlepath"
        case .settings: return "person.2.badge.gearshape"
        }
    }
}

struct ContentView: View {
    @ObservedObject var store = AppStore.shared
    @ObservedObject var remoteEngine = RemoteControlEngine.shared
    @ObservedObject var tunnel = RemoteTunnelManager.shared
    @State private var selectedTab: MacTab = .transfer
    @State private var isDropTargeted = false
    @State private var toastMessage: String? = nil
    @State private var showTextSheet = false
    @State private var draftText = ""
    @State private var promptCustomName = ""
    @State private var showPinSheet = false
    @State private var draftPin = ""
    @State private var showCloudflareBackup = false
    @State private var showAdvancedTunnel = false
    @State private var draftTunnelToken = ""

    var body: some View {
        NavigationSplitView {
            sidebar
                .navigationSplitViewColumnWidth(min: 230, ideal: 250, max: 280)
        } detail: {
            ZStack(alignment: .bottom) {
                Group {
                    switch selectedTab {
                    case .transfer:
                        transferView
                    case .remote:
                        remoteControlView
                    case .history:
                        historyView
                    case .settings:
                        settingsView
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                if let msg = toastMessage {
                    Text(msg)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundColor(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 9)
                        .background(Capsule().fill(Color.black.opacity(0.84)))
                        .padding(.bottom, 16)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
        }
        .frame(minWidth: 820, minHeight: 580)
        .sheet(isPresented: $showTextSheet) {
            VStack(alignment: .leading, spacing: 12) {
                Text("输入要发送的文字或网页链接")
                    .font(.headline)
                TextEditor(text: $draftText)
                    .font(.body)
                    .frame(height: 120)
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(Color.gray.opacity(0.3)))
                HStack {
                    Spacer()
                    Button("取消") { showTextSheet = false }
                    Button("放入待发栏") {
                        store.stagedText = draftText.trimmingCharacters(in: .whitespacesAndNewlines)
                        showTextSheet = false
                        showToast("已备好文字，点击右侧设备即可发送")
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .padding(20)
            .frame(width: 420)
        }
        .sheet(isPresented: $showPinSheet) {
            VStack(alignment: .leading, spacing: 12) {
                Text("自定义远程控制安全密码（PIN）")
                    .font(.headline)
                Text("建议设置 6 位数字或字母组合。修改后所有已登录的手机会话会自动失效，需用新密码重新验证。")
                    .font(.caption)
                    .foregroundColor(.secondary)
                TextField("请输入 4~16 位新密码", text: $draftPin)
                    .textFieldStyle(.roundedBorder)
                HStack {
                    Spacer()
                    Button("取消") { showPinSheet = false }
                    Button("保存并生效") {
                        if store.updateRemotePin(draftPin) {
                            showPinSheet = false
                            showToast("已更新远控安全密码")
                        } else {
                            showToast("密码长度需在 4~16 位之间")
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(draftPin.trimmingCharacters(in: .whitespacesAndNewlines).count < 4)
                }
            }
            .padding(20)
            .frame(width: 380)
        }
        .sheet(item: $store.postTransferPrompt) { prompt in
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Image(systemName: "person.badge.plus")
                        .font(.title2)
                        .foregroundColor(.accentColor)
                    Text("传输完成 · 添加为联络人？")
                        .font(.headline)
                }
                Text("将这台设备登记为「我的联络人」后，以后自动置顶、免确认高速互传。")
                    .font(.callout)
                    .foregroundColor(.secondary)
                TextField("联络人备注名称", text: $promptCustomName)
                    .textFieldStyle(.roundedBorder)
                    .onAppear { promptCustomName = prompt.peerName }
                HStack {
                    Spacer()
                    Button("暂不") { store.postTransferPrompt = nil }
                    Button("登记为联络人") {
                        store.promoteToContact(
                            peerId: prompt.peerId,
                            name: promptCustomName,
                            deviceModel: prompt.deviceModel,
                            token: prompt.token,
                            ip: prompt.ip,
                            port: prompt.port,
                            peerKind: prompt.peerKind
                        )
                        showToast("已登记「\(promptCustomName)」为永久联络人")
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
            .padding(22)
            .frame(width: 400)
        }
    }

    // MARK: - Sidebar

    private var sidebar: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                ZStack {
                    RoundedRectangle(cornerRadius: 10)
                        .fill(LinearGradient(colors: [Color.blue, Color.indigo], startPoint: .topLeading, endPoint: .bottomTrailing))
                        .frame(width: 36, height: 36)
                    Image(systemName: "antenna.radiowaves.left.and.right")
                        .foregroundColor(.white)
                        .font(.system(size: 17, weight: .semibold))
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("灵犀隔空")
                        .font(.headline)
                    HStack(spacing: 5) {
                        Circle()
                            .fill(store.isServerRunning ? Color.green : Color.orange)
                            .frame(width: 7, height: 7)
                        Text(store.isServerRunning ? "服务在线" : "已暂停")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                }
            }
            .padding(.horizontal, 12)
            .padding(.top, 10)

            List(MacTab.allCases, selection: $selectedTab) { tab in
                Label(tab.rawValue, systemImage: tab.icon)
                    .tag(tab)
            }
            .listStyle(.sidebar)
            .frame(maxHeight: 196)

            Divider()

            // Direct Connect QR card for iPhone / Phones (100% LAN IP, zero blank screen!)
            VStack(alignment: .leading, spacing: 8) {
                Text("手机浏览器免安装直连")
                    .font(.caption)
                    .fontWeight(.semibold)
                    .foregroundColor(.secondary)

                if let qr = generateQrImage(from: store.bestUrl) {
                    HStack {
                        Spacer()
                        Image(nsImage: qr)
                            .interpolation(.none)
                            .resizable()
                            .frame(width: 128, height: 128)
                            .padding(6)
                            .background(Color.white)
                            .cornerRadius(10)
                        Spacer()
                    }
                }

                Text(store.bestUrl)
                    .font(.system(size: 11.5, design: .monospaced))
                    .textSelection(.enabled)
                    .lineLimit(1)
                    .truncationMode(.middle)

                HStack(spacing: 6) {
                    Button {
                        copyText(store.bestUrl)
                        showToast("已复制 Mac 局域网地址")
                    } label: {
                        Label("复制地址", systemImage: "doc.on.doc")
                            .frame(maxWidth: .infinity)
                    }
                    .controlSize(.small)

                    Button {
                        NSWorkspace.shared.open(store.downloadsDir)
                    } label: {
                        Label("接收目录", systemImage: "folder")
                            .frame(maxWidth: .infinity)
                    }
                    .controlSize(.small)
                }
            }
            .padding(12)
            .background(RoundedRectangle(cornerRadius: 12).fill(Color(nsColor: .controlBackgroundColor)))
            .padding(.horizontal, 10)
            .padding(.bottom, 12)
        }
    }

    // MARK: - Transfer Tab

    private var transferView: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                // Header status bar
                HStack {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Mac 隔空传输中心")
                            .font(.title2)
                            .fontWeight(.bold)
                        Text("三星 S25 可直接搜到本 Mac 免扫码秒传（网址自动弹开、文件自动存「下载/AirBridge」）；iPhone 浏览器打开左侧地址即可双向互传。")
                            .font(.callout)
                            .foregroundColor(.secondary)
                    }
                    Spacer()
                    Button {
                        NetworkEngine.shared.broadcastNow()
                        NetworkEngine.shared.refreshIp()
                        showToast("已向局域网广播并刷新附近设备")
                    } label: {
                        Label("刷新广播", systemImage: "arrow.clockwise")
                    }
                }

                // Drag & Drop + File/Media/Clipboard picker card
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("准备发送给手机的内容")
                            .font(.headline)
                        Spacer()
                        if stagedCount > 0 {
                            Button("清空 (\(stagedCount))") {
                                store.stagedFileUrls.removeAll()
                                store.stagedText = ""
                            }
                            .buttonStyle(.borderless)
                            .foregroundColor(.secondary)
                        }
                    }

                    VStack(spacing: 8) {
                        Image(systemName: "arrow.down.doc.fill")
                            .font(.system(size: 28))
                            .foregroundColor(isDropTargeted ? .accentColor : .secondary)
                        Text("把任意文件、照片、视频拖到这里")
                            .font(.headline)
                        Text("或点击下方按钮选择文件 / 读取 Mac 剪贴板")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 20)
                    .background(
                        RoundedRectangle(cornerRadius: 14)
                            .strokeBorder(style: StrokeStyle(lineWidth: 2, dash: [6]))
                            .foregroundColor(isDropTargeted ? .accentColor : .gray.opacity(0.35))
                            .background(RoundedRectangle(cornerRadius: 14).fill(isDropTargeted ? Color.accentColor.opacity(0.1) : Color.clear))
                    )
                    .onDrop(of: [UTType.fileURL], isTargeted: $isDropTargeted) { providers in
                        handleDrop(providers)
                        return true
                    }

                    HStack(spacing: 10) {
                        Button {
                            pickFilesFromFinder()
                        } label: {
                            Label("选择媒体 / 文件", systemImage: "photo.on.rectangle.angled")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)

                        Button {
                            if let str = NSPasteboard.general.string(forType: .string), !str.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                store.stagedText = str
                                showToast("已载入 Mac 剪贴板，点下方设备发送")
                            } else {
                                showToast("Mac 剪贴板里没有文字")
                            }
                        } label: {
                            Label("载入剪贴板", systemImage: "doc.on.clipboard")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)

                        Button {
                            draftText = store.stagedText
                            showTextSheet = true
                        } label: {
                            Label("写文字 / 网址", systemImage: "text.bubble")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                    }

                    if stagedCount > 0 {
                        HStack(spacing: 10) {
                            Image(systemName: "checkmark.circle.fill").foregroundColor(.green)
                            Text(stagedSummaryText)
                                .font(.callout)
                                .fontWeight(.medium)
                            Spacer()
                            Button {
                                sendStagedTo(
                                    targetId: "*",
                                    targetName: "所有手机（共享池）",
                                    peerModel: "Shared Hub",
                                    peerKind: .webSession,
                                    ip: nil,
                                    port: nil,
                                    token: nil,
                                    isTrusted: true
                                )
                            } label: {
                                Label("发到共享池（iPhone/安卓均可领）", systemImage: "paperplane.fill")
                            }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)
                        }
                        .padding(10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(RoundedRectangle(cornerRadius: 10).fill(Color.green.opacity(0.12)))
                    }
                }
                .padding(16)
                .background(RoundedRectangle(cornerRadius: 16).fill(Color(nsColor: .controlBackgroundColor)))

                // Trusted Contacts
                if !store.contacts.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("我的联络人（已登记设备）")
                            .font(.headline)
                        ForEach(store.contacts) { contact in
                            let online = store.onlinePeerIds.contains(contact.id) ||
                                store.nearbyPeers.contains { $0.id == contact.id || $0.ip == contact.lastIp }
                            HStack(spacing: 12) {
                                Image(systemName: contact.peerKind == .androidApp ? "smartphone" : "iphone")
                                    .font(.title2)
                                    .foregroundColor(.accentColor)
                                    .frame(width: 36)
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: 5) {
                                        Text(contact.name).fontWeight(.semibold)
                                        Image(systemName: "star.fill").font(.caption).foregroundColor(.orange)
                                    }
                                    Text(online ? "实时在线 · 可立即发送" : "已登记联络人 · \(contact.lastIp ?? "局域网")")
                                        .font(.caption)
                                        .foregroundColor(online ? .green : .secondary)
                                }
                                Spacer()
                                Button {
                                    sendStagedTo(
                                        targetId: contact.id,
                                        targetName: contact.name,
                                        peerModel: contact.deviceModel,
                                        peerKind: contact.peerKind,
                                        ip: contact.lastIp,
                                        port: contact.peerPort,
                                        token: contact.token,
                                        isTrusted: true
                                    )
                                } label: {
                                    Label("发送给它", systemImage: "paperplane.fill")
                                }
                                .buttonStyle(.borderedProminent)
                                .disabled(stagedCount == 0)
                            }
                            .padding(12)
                            .background(RoundedRectangle(cornerRadius: 14).fill(Color(nsColor: .controlBackgroundColor)))
                        }
                    }
                }

                // Nearby Discovered Devices
                VStack(alignment: .leading, spacing: 10) {
                    let contactIds = Set(store.contacts.map { $0.id })
                    let guests = store.nearbyPeers.filter { !$0.isTrustedContact && !contactIds.contains($0.id) }

                    HStack {
                        Text("当前局域网附近设备 (\(guests.count))")
                            .font(.headline)
                        Spacer()
                    }

                    if guests.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("暂未发现其他在线设备")
                                .font(.callout)
                                .fontWeight(.medium)
                            Text("• 三星 S25：打开手机上的「灵犀隔空」，它会自动搜到本 Mac（绿色在线），直接点即可传图/传网页！\n• iPhone：用系统相机扫左侧二维码或在 Safari 打开 \(store.bestUrl)，立刻出现在这里双向互传。")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                        .padding(14)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(RoundedRectangle(cornerRadius: 14).fill(Color(nsColor: .controlBackgroundColor)))
                    } else {
                        ForEach(guests) { peer in
                            HStack(spacing: 12) {
                                Image(systemName: peer.kind == .androidApp ? "smartphone" : "iphone")
                                    .font(.title2)
                                    .foregroundColor(.green)
                                    .frame(width: 36)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(peer.name).fontWeight(.semibold)
                                    Text("\(peer.deviceModel) · \(peer.ip)")
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                }
                                Spacer()
                                Button {
                                    store.promoteToContact(
                                        peerId: peer.id,
                                        name: peer.name,
                                        deviceModel: peer.deviceModel,
                                        token: peer.token,
                                        ip: peer.ip,
                                        port: peer.port > 0 ? peer.port : nil,
                                        peerKind: peer.kind
                                    )
                                    showToast("已将 \(peer.name) 添加为联络人")
                                } label: {
                                    Label("加联络人", systemImage: "person.badge.plus")
                                }
                                .buttonStyle(.bordered)

                                Button {
                                    sendStagedTo(
                                        targetId: peer.id,
                                        targetName: peer.name,
                                        peerModel: peer.deviceModel,
                                        peerKind: peer.kind,
                                        ip: peer.ip,
                                        port: peer.port > 0 ? peer.port : nil,
                                        token: peer.token,
                                        isTrusted: false
                                    )
                                } label: {
                                    Label("发送", systemImage: "paperplane.fill")
                                }
                                .buttonStyle(.borderedProminent)
                                .disabled(stagedCount == 0)
                            }
                            .padding(12)
                            .background(RoundedRectangle(cornerRadius: 14).fill(Color(nsColor: .controlBackgroundColor)))
                        }
                    }
                }
            }
            .padding(22)
        }
    }

    // MARK: - Remote Control Tab (Screen + Input + 5G Tunnel + PIN Security)

    private var remoteControlView: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("手机远程控制 Mac mini（含 5G 外网穿透）")
                            .font(.title2)
                            .fontWeight(.bold)
                        Text("iPhone / 安卓手机均可零安装直控本 Mac：实时看屏、触控板、中文打字、音量/锁屏，并可一键开启免费 HTTPS 5G 外网通道。")
                            .font(.callout)
                            .foregroundColor(.secondary)
                    }
                    Spacer()
                    Toggle("启用远控", isOn: Binding(
                        get: { store.settings.remoteControlEnabled },
                        set: { v in
                            var s = store.settings
                            s.remoteControlEnabled = v
                            store.saveSettings(s)
                            if !v { RemoteControlEngine.shared.stopCaptureStream() }
                        }
                    ))
                    .toggleStyle(.switch)
                }

                // 0. Zero-App Native 5G IPv6 Direct Card (if home broadband provides global IPv6!)
                if let ip6Remote = store.ipv6RemoteUrl, let ip6Hub = store.ipv6HubUrl {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Label("5G 零软件原生直连 · 公网 IPv6（免 Tailscale、延迟最低）", systemImage: "bolt.shield.fill")
                                .font(.headline)
                            Spacer()
                            Text("已检测到公网 IPv6")
                                .font(.caption)
                                .fontWeight(.semibold)
                                .padding(.horizontal, 9)
                                .padding(.vertical, 3)
                                .background(Capsule().fill(Color.green.opacity(0.18)))
                                .foregroundColor(.green)
                        }
                        HStack(alignment: .center, spacing: 16) {
                            if let qr = generateQrImage(from: ip6Remote) {
                                Image(nsImage: qr)
                                    .interpolation(.none)
                                    .resizable()
                                    .frame(width: 124, height: 124)
                                    .padding(6)
                                    .background(Color.white)
                                    .cornerRadius(10)
                            }
                            VStack(alignment: .leading, spacing: 7) {
                                Text("手机切 5G（不用开 Tailscale / 梯子）直接扫码测试：")
                                    .font(.subheadline)
                                    .fontWeight(.semibold)
                                Text(ip6Remote)
                                    .font(.system(size: 12, design: .monospaced))
                                    .textSelection(.enabled)
                                    .padding(7)
                                    .background(RoundedRectangle(cornerRadius: 8).fill(Color.primary.opacity(0.06)))
                                HStack(spacing: 8) {
                                    Button {
                                        copyText(ip6Remote)
                                        showToast("已复制 5G IPv6 远控链接")
                                    } label: {
                                        Label("复制 IPv6 远控链接", systemImage: "doc.on.doc")
                                    }
                                    .buttonStyle(.borderedProminent)
                                    .controlSize(.small)

                                    Button {
                                        copyText(ip6Hub)
                                        showToast("已复制 5G IPv6 传文件链接")
                                    } label: {
                                        Label("复制 IPv6 传文件", systemImage: "folder")
                                    }
                                    .controlSize(.small)
                                }
                                Text("说明：全程强制 6 位 PIN 密码保护。如果手机 5G 扫码提示超时，只需在小米/家里路由器后台（192.168.31.1）关闭「IPv6 防火墙」或放行本机 8766 端口即可直连！")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }
                    }
                    .padding(16)
                    .background(RoundedRectangle(cornerRadius: 16).fill(Color(nsColor: .controlBackgroundColor)))
                }

                // 1. Primary 5G Permanent Direct Card: Tailscale Mesh (Zero TLS block in China 5G + Fixed URL forever!)
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Label("5G 永久远程控制 · Tailscale 专网（推荐）", systemImage: "antenna.radiowaves.left.and.right.circle.fill")
                            .font(.headline)
                        Spacer()
                        Text(store.tailscaleRemoteUrl != nil ? "5G 永久在线" : "待开启 Tailscale")
                            .font(.caption)
                            .fontWeight(.semibold)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 3)
                            .background(Capsule().fill((store.tailscaleRemoteUrl != nil ? Color.green : Color.orange).opacity(0.18)))
                            .foregroundColor(store.tailscaleRemoteUrl != nil ? .green : .orange)
                    }

                    if let tsRemote = store.tailscaleRemoteUrl, let tsHub = store.tailscaleHubUrl {
                        Text("已自动检测到 Tailscale 专属内网 IP（\(store.tailscaleIp ?? "")）。国内 5G 直连零阻断、低延迟，且重启电脑网址永久不变！")
                            .font(.callout)
                            .foregroundColor(.green)

                        HStack(alignment: .center, spacing: 16) {
                            if let qr = generateQrImage(from: tsRemote) {
                                Image(nsImage: qr)
                                    .interpolation(.none)
                                    .resizable()
                                    .frame(width: 132, height: 132)
                                    .padding(6)
                                    .background(Color.white)
                                    .cornerRadius(10)
                            }
                            VStack(alignment: .leading, spacing: 8) {
                                Text("手机打开 Tailscale 后，扫这个永久 5G 码（建议添加到主屏幕）")
                                    .font(.subheadline)
                                    .fontWeight(.semibold)
                                Text(tsRemote)
                                    .font(.system(size: 13, weight: .medium, design: .monospaced))
                                    .textSelection(.enabled)
                                    .padding(8)
                                    .background(RoundedRectangle(cornerRadius: 8).fill(Color.primary.opacity(0.06)))
                                HStack(spacing: 8) {
                                    Button {
                                        copyText(tsRemote)
                                        showToast("已复制 5G 永久远控链接")
                                    } label: {
                                        Label("复制 5G 远控链接", systemImage: "doc.on.doc")
                                    }
                                    .buttonStyle(.borderedProminent)
                                    .controlSize(.small)

                                    Button {
                                        copyText(tsHub)
                                        showToast("已复制 5G 永久传文件链接")
                                    } label: {
                                        Label("复制 5G 传文件链接", systemImage: "folder.badge.person.crop")
                                    }
                                    .controlSize(.small)

                                    Button {
                                        NetworkEngine.shared.refreshIp()
                                        showToast("已刷新网卡状态")
                                    } label: {
                                        Label("刷新", systemImage: "arrow.clockwise")
                                    }
                                    .controlSize(.small)
                                }
                                Text("提示：出门前勾上下方「保持 Mac 不休眠」，手机在外面用 5G 打开 Tailscale 开关，点桌面图标输入 6 位密码即秒连 Mac mini！")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }
                    } else {
                        Text("未检测到运行中的 Tailscale 虚拟网卡（100.64.x.x）。在 Mac 和手机各装一次免费的 Tailscale 并登录同一个账号，这里就会自动生成永久不变的 5G 专属远控二维码。")
                            .font(.callout)
                            .foregroundColor(.secondary)

                        HStack(spacing: 10) {
                            if FileManager.default.fileExists(atPath: "/Applications/Tailscale.app") {
                                Button {
                                    NSWorkspace.shared.open(URL(fileURLWithPath: "/Applications/Tailscale.app"))
                                } label: {
                                    Label("打开 Tailscale 并登录", systemImage: "play.circle.fill")
                                }
                                .buttonStyle(.borderedProminent)
                            } else {
                                Button {
                                    copyText("brew install --cask tailscale && open /Applications/Tailscale.app")
                                    showToast("已复制 Mac 安装命令，粘贴到终端回车即可安装")
                                } label: {
                                    Label("复制 Mac 一键安装命令", systemImage: "terminal.fill")
                                }
                                .buttonStyle(.borderedProminent)

                                Button {
                                    if let u = URL(string: "https://tailscale.com/download") {
                                        NSWorkspace.shared.open(u)
                                    }
                                } label: {
                                    Label("官网下载", systemImage: "safari")
                                }
                                .buttonStyle(.bordered)
                            }

                            Button {
                                NetworkEngine.shared.refreshIp()
                                showToast(store.tailscaleIp != nil ? "已检测到 Tailscale：\(store.tailscaleIp!)" : "暂未检测到 Tailscale，请确认已登录并连接")
                            } label: {
                                Label("刷新检测 Tailscale", systemImage: "arrow.clockwise")
                            }
                            .buttonStyle(.bordered)
                        }
                    }

                    Divider()

                    HStack {
                        Toggle("保持 Mac mini 不休眠（出门 5G 远控必勾）", isOn: Binding(
                            get: { remoteEngine.keepAwakeActive },
                            set: { v in
                                remoteEngine.setKeepAwake(v)
                                var s = store.settings
                                s.keepMacAwake = v
                                store.saveSettings(s)
                                showToast(v ? "已开启防休眠，Mac 将持续在线" : "已恢复系统默认休眠")
                            }
                        ))
                        .toggleStyle(.checkbox)
                        Spacer()
                    }

                    // Secondary backup: Cloudflare Tunnel (collapsed by default so UI stays clean)
                    DisclosureGroup("备用穿透：Cloudflare 临时/固定隧道（适合海外网络或自有域名）", isExpanded: $showCloudflareBackup) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text(tunnel.statusText)
                                .font(.caption)
                                .foregroundColor(tunnel.publicRemoteUrl != nil ? .green : .secondary)

                            HStack(spacing: 10) {
                                if tunnel.cloudflaredPath == nil {
                                    Button {
                                        tunnel.installCloudflared { ok, msg in
                                            showToast(msg)
                                            if ok {
                                                tunnel.start(localPort: store.settings.port, customToken: store.settings.customTunnelToken)
                                            }
                                        }
                                    } label: {
                                        Label(tunnel.isInstallingBinary ? "正在安装..." : "安装 cloudflared", systemImage: "arrow.down.circle")
                                    }
                                    .controlSize(.small)
                                    .disabled(tunnel.isInstallingBinary)
                                } else if tunnel.isRunning {
                                    Button(role: .destructive) {
                                        tunnel.stop()
                                        showToast("已关闭 Cloudflare 隧道")
                                    } label: {
                                        Label("关闭隧道", systemImage: "stop.circle")
                                    }
                                    .controlSize(.small)
                                } else {
                                    Button {
                                        tunnel.start(localPort: store.settings.port, customToken: store.settings.customTunnelToken)
                                    } label: {
                                        Label("开启 Cloudflare 隧道", systemImage: "globe")
                                    }
                                    .controlSize(.small)
                                }
                            }

                            if let pubRemote = tunnel.publicRemoteUrl {
                                HStack(spacing: 8) {
                                    Text(pubRemote)
                                        .font(.system(size: 11.5, design: .monospaced))
                                        .textSelection(.enabled)
                                    Button("复制") {
                                        copyText(pubRemote)
                                        showToast("已复制 Cloudflare 远控链接")
                                    }
                                    .controlSize(.small)
                                }
                            }

                            HStack {
                                SecureField("可选：自定义 Cloudflare 固定域名隧道 Token", text: $draftTunnelToken)
                                    .textFieldStyle(.roundedBorder)
                                    .onAppear { draftTunnelToken = store.settings.customTunnelToken }
                                Button("保存") {
                                    var s = store.settings
                                    s.customTunnelToken = draftTunnelToken.trimmingCharacters(in: .whitespacesAndNewlines)
                                    store.saveSettings(s)
                                    showToast(s.customTunnelToken.isEmpty ? "已切回免费临时隧道" : "已保存固定隧道 Token")
                                }
                                .controlSize(.small)
                            }
                        }
                        .padding(.top, 6)
                    }
                    .font(.caption)
                    .foregroundColor(.secondary)
                }
                .padding(16)
                .background(RoundedRectangle(cornerRadius: 16).fill(Color(nsColor: .controlBackgroundColor)))

                // 2. 6-Digit Security PIN Card + LAN Remote URL
                HStack(alignment: .top, spacing: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        Label("6 位远控安全密码（PIN）", systemImage: "lock.shield.fill")
                            .font(.headline)
                        Text(store.settings.remotePin)
                            .font(.system(size: 32, weight: .bold, design: .monospaced))
                            .tracking(4)
                            .textSelection(.enabled)
                        HStack(spacing: 8) {
                            Button {
                                copyText(store.settings.remotePin)
                                showToast("已复制 6 位安全密码")
                            } label: {
                                Label("复制", systemImage: "doc.on.doc")
                            }
                            .controlSize(.small)

                            Button {
                                store.regenerateRemotePin()
                                showToast("已生成新密码并断开所有旧会话")
                            } label: {
                                Label("随机换新", systemImage: "arrow.triangle.2.circlepath")
                            }
                            .controlSize(.small)

                            Button {
                                draftPin = store.settings.remotePin
                                showPinSheet = true
                            } label: {
                                Label("自定义", systemImage: "pencil")
                            }
                            .controlSize(.small)
                        }
                        Text("手机无论在局域网还是 5G 外网，进入远控页面都必须输入此密码。")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(16)
                    .background(RoundedRectangle(cornerRadius: 16).fill(Color(nsColor: .controlBackgroundColor)))

                    VStack(alignment: .leading, spacing: 10) {
                        Label("局域网极速远控", systemImage: "wifi")
                            .font(.headline)
                        HStack(spacing: 12) {
                            if let qr = generateQrImage(from: store.remoteLanUrl) {
                                Image(nsImage: qr)
                                    .interpolation(.none)
                                    .resizable()
                                    .frame(width: 92, height: 92)
                                    .padding(4)
                                    .background(Color.white)
                                    .cornerRadius(8)
                            }
                            VStack(alignment: .leading, spacing: 6) {
                                Text("在家同 Wi-Fi 下扫码直控（毫秒级延迟）")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                                Text(store.remoteLanUrl)
                                    .font(.system(size: 11.5, design: .monospaced))
                                    .textSelection(.enabled)
                                    .lineLimit(2)
                                Button {
                                    copyText(store.remoteLanUrl)
                                    showToast("已复制局域网远控地址")
                                } label: {
                                    Label("复制局域网地址", systemImage: "doc.on.doc")
                                }
                                .controlSize(.small)
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(16)
                    .background(RoundedRectangle(cornerRadius: 16).fill(Color(nsColor: .controlBackgroundColor)))
                }

                // 3. macOS System Permissions Check Card
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Label("macOS 远控权限体检（首次使用需勾选一次）", systemImage: "checkmark.shield.fill")
                            .font(.headline)
                        Spacer()
                        Button {
                            remoteEngine.resetStalePermissions()
                            showToast("已清理旧版本权限记录，请在系统设置重新勾选后重启 App")
                        } label: {
                            Label("更新后权限失效？一键重置", systemImage: "arrow.counterclockwise")
                        }
                        .controlSize(.small)

                        Button {
                            remoteEngine.refreshPermissions()
                            showToast("已刷新权限状态")
                        } label: {
                            Label("刷新检测", systemImage: "arrow.clockwise")
                        }
                        .controlSize(.small)
                    }

                    HStack {
                        Image(systemName: remoteEngine.hasScreenRecording ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                            .foregroundColor(remoteEngine.hasScreenRecording ? .green : .orange)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("屏幕录制权限（用于手机实时看到 Mac 画面）")
                                .fontWeight(.medium)
                            Text(remoteEngine.hasScreenRecording ? "已授权 ✓（仅手机观看时自动采屏，闲置 0% 占用）" : "未授权：请在系统设置中勾选「灵犀隔空」，勾选后需重启一次 App")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                        Spacer()
                        Button(remoteEngine.hasScreenRecording ? "打开设置" : "去授权") {
                            remoteEngine.requestScreenRecordingPermission()
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }

                    Divider()

                    HStack {
                        Image(systemName: remoteEngine.hasAccessibility ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                            .foregroundColor(remoteEngine.hasAccessibility ? .green : .orange)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("辅助功能权限（用于手机控制 Mac 鼠标、触控板与键盘）")
                                .fontWeight(.medium)
                            Text(remoteEngine.hasAccessibility ? "已授权 ✓" : "未授权：请在系统设置 → 辅助功能中开启「灵犀隔空」")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                        Spacer()
                        Button(remoteEngine.hasAccessibility ? "打开设置" : "去授权") {
                            remoteEngine.requestAccessibilityPermission()
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                }
                .padding(16)
                .background(RoundedRectangle(cornerRadius: 16).fill(Color(nsColor: .controlBackgroundColor)))
            }
            .padding(22)
        }
        .onAppear {
            NetworkEngine.shared.refreshIp()
            remoteEngine.refreshPermissions()
            tunnel.refreshBinaryDetection()
        }
    }

    // MARK: - History Tab

    private var historyView: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("传输记录 (\(store.transfers.count))")
                    .font(.title2)
                    .fontWeight(.bold)
                Spacer()
                Button {
                    NSWorkspace.shared.open(store.downloadsDir)
                } label: {
                    Label("打开下载文件夹", systemImage: "folder")
                }
            }
            .padding(.horizontal, 22)
            .padding(.top, 20)

            if store.transfers.isEmpty {
                Spacer()
                HStack {
                    Spacer()
                    Text("暂无收发记录")
                        .foregroundColor(.secondary)
                    Spacer()
                }
                Spacer()
            } else {
                ScrollView {
                    LazyVStack(spacing: 10) {
                        ForEach(store.transfers) { item in
                            HStack(alignment: .center, spacing: 12) {
                                Image(systemName: item.kind == .text ? "text.quote" : (item.mimeType.hasPrefix("image/") ? "photo.fill" : (item.mimeType.hasPrefix("video/") ? "film.fill" : "doc.fill")))
                                    .font(.title3)
                                    .foregroundColor(.accentColor)
                                    .frame(width: 30, height: 30)
                                    .background(RoundedRectangle(cornerRadius: 8).fill(Color.accentColor.opacity(0.12)))

                                VStack(alignment: .leading, spacing: 4) {
                                    Text(item.kind == .text ? (item.textContent ?? "") : item.fileName)
                                        .font(.system(size: 13.5, weight: .semibold))
                                        .lineLimit(item.kind == .text ? 2 : 1)
                                        .truncationMode(.middle)
                                        .fixedSize(horizontal: false, vertical: true)
                                    let dir = item.direction == .incoming ? "\(item.contactName) → Mac" : "Mac → \(item.contactName)"
                                    Text("\(dir) · \(AppStore.formatBytes(item.sizeBytes))")
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                        .lineLimit(1)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)

                                HStack(spacing: 6) {
                                    if item.kind == .text, let txt = item.textContent {
                                        if let url = NetworkEngine.extractFirstUrl(from: txt) {
                                            Button("打开网页") { NSWorkspace.shared.open(url) }
                                                .controlSize(.small)
                                        }
                                        Button("复制") {
                                            copyText(txt)
                                            showToast("已复制到剪贴板")
                                        }
                                        .controlSize(.small)
                                    } else if let path = item.localPath, FileManager.default.fileExists(atPath: path) {
                                        Button("访达显示") {
                                            NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: path)])
                                        }
                                        .controlSize(.small)
                                        Button("转给手机") {
                                            store.forwardItemToAllPhones(item)
                                            showToast("已推送到三端共享池，手机打开即可下载")
                                        }
                                        .controlSize(.small)
                                    }
                                    if !item.isFromTrustedContact && !store.contacts.contains(where: { $0.id == item.contactId }) {
                                        Button("+ 联络人") {
                                            store.promoteToContact(
                                                peerId: item.contactId,
                                                name: item.contactName,
                                                deviceModel: item.peerModel,
                                                token: item.peerToken,
                                                ip: item.peerIp,
                                                port: item.peerPort,
                                                peerKind: item.peerKind
                                            )
                                            showToast("已添加为联络人")
                                        }
                                        .controlSize(.small)
                                    }
                                    Button(role: .destructive) {
                                        store.deleteTransfer(item.id)
                                    } label: {
                                        Image(systemName: "trash")
                                    }
                                    .buttonStyle(.borderless)
                                }
                                .fixedSize(horizontal: true, vertical: false)
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 12)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(RoundedRectangle(cornerRadius: 12).fill(Color(nsColor: .controlBackgroundColor)))
                        }
                    }
                    .padding(.horizontal, 22)
                    .padding(.vertical, 8)
                }
            }
        }
    }

    // MARK: - Settings Tab

    private var settingsView: some View {
        Form {
            Section("Mac 自动化行为（手机发给 Mac）") {
                Toggle("收到网页链接时，自动在 Mac 默认浏览器弹开", isOn: Binding(
                    get: { store.settings.autoOpenUrls },
                    set: { v in var s = store.settings; s.autoOpenUrls = v; store.saveSettings(s) }
                ))
                Toggle("收到文字/网址时，自动写入 Mac 剪贴板", isOn: Binding(
                    get: { store.settings.autoCopyText },
                    set: { v in var s = store.settings; s.autoCopyText = v; store.saveSettings(s) }
                ))
                Toggle("收到文件或文字时弹出 macOS 系统通知", isOn: Binding(
                    get: { store.settings.showNotifications },
                    set: { v in var s = store.settings; s.showNotifications = v; store.saveSettings(s) }
                ))
            }

            Section("本机信息与服务") {
                HStack {
                    Text("本机名称")
                    Spacer()
                    Text(store.settings.deviceName).foregroundColor(.secondary)
                }
                HStack {
                    Text("局域网直连地址")
                    Spacer()
                    Text(store.bestUrl).font(.system(.body, design: .monospaced)).textSelection(.enabled)
                }
                if let bUrl = store.bonjourUrl {
                    HStack {
                        Text("Bonjour 固定地址")
                        Spacer()
                        Text(bUrl).font(.system(.body, design: .monospaced)).textSelection(.enabled)
                    }
                }
                HStack {
                    Text("文件保存目录")
                    Spacer()
                    Button(store.downloadsDir.path) {
                        NSWorkspace.shared.open(store.downloadsDir)
                    }
                    .buttonStyle(.link)
                }
            }

            Section("已登记联络人管理 (\(store.contacts.count))") {
                if store.contacts.isEmpty {
                    Text("暂无已登记联络人").foregroundColor(.secondary)
                } else {
                    ForEach(store.contacts) { contact in
                        HStack {
                            VStack(alignment: .leading) {
                                Text(contact.name).fontWeight(.medium)
                                Text("\(contact.deviceModel) · \(contact.lastIp ?? "-")")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                            Spacer()
                            Button("移除", role: .destructive) {
                                store.removeContact(contact.id)
                            }
                            .controlSize(.small)
                        }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .padding(8)
    }

    // MARK: - Actions & Helpers

    private var stagedCount: Int {
        store.stagedFileUrls.count + (store.stagedText.isEmpty ? 0 : 1)
    }

    private var stagedSummaryText: String {
        var parts: [String] = []
        if !store.stagedFileUrls.isEmpty { parts.append("\(store.stagedFileUrls.count) 个文件/媒体") }
        if !store.stagedText.isEmpty { parts.append("1 段文字") }
        return "已备好 \(parts.joined(separator: " + ")) · 点击下方任意设备立即发送"
    }

    private func pickFilesFromFinder() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.canChooseDirectories = false
        panel.canChooseFiles = true
        if panel.runModal() == .OK {
            let existing = Set(store.stagedFileUrls)
            let additions = panel.urls.filter { !existing.contains($0) }
            store.stagedFileUrls.append(contentsOf: additions)
            showToast("已选择 \(store.stagedFileUrls.count) 个文件")
        }
    }

    private func handleDrop(_ providers: [NSItemProvider]) {
        for p in providers {
            p.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                if let data = item as? Data, let url = URL(dataRepresentation: data, relativeTo: nil) {
                    DispatchQueue.main.async {
                        if !store.stagedFileUrls.contains(url) {
                            store.stagedFileUrls.append(url)
                        }
                    }
                } else if let url = item as? URL {
                    DispatchQueue.main.async {
                        if !store.stagedFileUrls.contains(url) {
                            store.stagedFileUrls.append(url)
                        }
                    }
                }
            }
        }
    }

    private func sendStagedTo(
        targetId: String,
        targetName: String,
        peerModel: String,
        peerKind: MacPeerKind,
        ip: String?,
        port: Int?,
        token: String?,
        isTrusted: Bool
    ) {
        let files = store.stagedFileUrls
        let text = store.stagedText
        guard !files.isEmpty || !text.isEmpty else { return }

        // Always copy into Mac Shared Hub outbox first so iPhone/web clients can download immediately too!
        var queuedCount = 0
        var firstError: String? = nil
        var queuedFileUrls: [URL] = []

        if !text.isEmpty {
            _ = store.queueOutgoingText(to: targetId, targetName: targetName, isTrusted: isTrusted, text: text)
            queuedCount += 1
        }
        for url in files {
            switch store.queueOutgoingFile(to: targetId, targetName: targetName, isTrusted: isTrusted, fileUrl: url) {
            case .success(let item):
                queuedCount += 1
                if let p = item.localPath {
                    queuedFileUrls.append(URL(fileURLWithPath: p))
                }
            case .failure(let err):
                firstError = err.localizedDescription
            }
        }

        if queuedCount == 0 {
            showToast(firstError ?? "无法读取所选文件，请重试")
            return
        }

        store.stagedFileUrls.removeAll()
        store.stagedText = ""

        // If target is an Android app peer (e.g. Samsung S25), try direct push AND let S25's outbound SSE channel pull seamlessly!
        if peerKind == .androidApp, let targetIp = ip, !targetIp.isEmpty {
            let targetPort = (port ?? 8765) > 0 ? (port ?? 8765) : 8765
            let hasLiveOutboundChannel = !store.onlinePeerIds.isEmpty
            if hasLiveOutboundChannel {
                showToast("已推送 \(queuedCount) 项给 \(targetName)（正在通过反向通道同步到手机相册 ✓）")
            } else {
                showToast("正在发送给 \(targetName)...")
            }
            DispatchQueue.global(qos: .userInitiated).async {
                var pushed = 0
                if !hasLiveOutboundChannel {
                    if !text.isEmpty {
                        let (ok, _) = NetworkEngine.shared.pushTextToAndroid(ip: targetIp, port: targetPort, text: text)
                        if ok { pushed += 1 }
                    }
                    for localUrl in queuedFileUrls {
                        let (ok, _) = NetworkEngine.shared.pushFileToAndroid(ip: targetIp, port: targetPort, fileUrl: localUrl)
                        if ok { pushed += 1 }
                    }
                }
                DispatchQueue.main.async {
                    if !hasLiveOutboundChannel {
                        if pushed > 0 {
                            self.showToast("已直接送达 \(targetName)（\(pushed) 项）✓")
                        } else {
                            self.showToast("已放入共享池（新版安卓 App 会自动通过反向通道拉取，或手机网页直接下载）")
                        }
                    }
                    if !isTrusted {
                        self.store.offerAddContactIfNeeded(
                            peerId: targetId,
                            peerName: targetName,
                            deviceModel: peerModel,
                            token: token ?? targetId,
                            ip: ip,
                            port: port,
                            peerKind: peerKind
                        )
                    }
                }
            }
        } else {
            showToast("已推送 \(queuedCount) 项给 \(targetName)（手机页面已实时弹出）")
            if !isTrusted && targetId != "*" {
                store.offerAddContactIfNeeded(
                    peerId: targetId,
                    peerName: targetName,
                    deviceModel: peerModel,
                    token: token ?? targetId,
                    ip: ip,
                    port: port,
                    peerKind: peerKind
                )
            }
        }
    }

    private func copyText(_ s: String) {
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(s, forType: .string)
    }

    private func showToast(_ msg: String) {
        withAnimation { toastMessage = msg }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.6) {
            withAnimation {
                if toastMessage == msg { toastMessage = nil }
            }
        }
    }

    private static let cpuQrContext = CIContext(options: [.useSoftwareRenderer: true])
    private static var qrImageCache: [String: NSImage] = [:]

    private func generateQrImage(from string: String) -> NSImage? {
        if let cached = Self.qrImageCache[string] {
            return cached
        }
        guard let data = string.data(using: .utf8),
              let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        filter.setValue(data, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let ciImg = filter.outputImage else { return nil }
        let scaled = ciImg.transformed(by: CGAffineTransform(scaleX: 8, y: 8))
        guard let cg = Self.cpuQrContext.createCGImage(scaled, from: scaled.extent) else { return nil }
        let nsImg = NSImage(cgImage: cg, size: NSSize(width: scaled.extent.width, height: scaled.extent.height))
        if Self.qrImageCache.count > 16 { Self.qrImageCache.removeAll() }
        Self.qrImageCache[string] = nsImg
        return nsImg
    }
}
