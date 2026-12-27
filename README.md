# 灵犀隔空 · AirBridge

**一套面向 Apple 生态（macOS + iPhone）、Windows 电脑与 Android（如三星 Galaxy）的私有局域网无损隔空传输系统。**

以常驻在线的 **macOS / Windows 原生桌面端** 为局域网中枢，彻底解决 LocalSend 搜不到设备、系统 AirDrop 每次需要手点「所有人（10 分钟）」、以及手机挂 VPN 导致局域网互传失败等痛点。

---

## 核心特性

- **四端无缝互通（macOS / Windows ↔ Android ↔ iPhone）**
  - **macOS 端**：100% 原生 SwiftUI + AppKit 应用（Apple Silicon 原生构建，约 1.1 MB），菜单栏静默常驻，支持拖拽文件发送、原图/视频/文档无损互传。
  - **Windows 端**：原生 .NET 8 WinForms 单文件绿色可执行程序（`AirBridge-Windows.exe`，双击即用、无需装运行库），托盘常驻、支持资源管理器拖拽发送、二维码直连、网址自动弹开与三端共享池。
  - **Android 端**：原生 Kotlin + Jetpack Compose 应用，支持首页直接选择「媒体 / 文件 / 文字 / 剪贴板」，支持安卓系统分享菜单直接推送。
  - **iPhone 端**：**零安装、免签名**！Safari 打开一次电脑局域网地址并「添加到主屏幕」，即拥有独立桌面图标与原生级存相册体验（`navigator.share` 调起 iOS 原生存图菜单）。
- **100% 字节级无损 & 零拷贝直传（Zero-Copy）**
  - 原图、HEIC/RAW、4K 视频、任意文件全程原始二进制流传输，**不做任何画质压缩、视频转码或 EXIF 裁剪**。
  - **Mac 和安卓发送本地文件时不产生副本**：只读引用原文件路径/URI 直接流式发送，0 字节额外硬盘垃圾占用；删除传输记录绝不删除原文件。
- **开着 VPN 也能双向收发（出站反向拉取通道）**
  - 安卓端内置 `MacHubSyncClient` 出站长连接（SSE），即使安卓端开启了限制入站的 VPN 代理软件，也能由手机主动出站完成 **Mac → Android** 与 **iPhone → Mac 共享池 → Android** 的自动无损拉取并写入系统相册。
- **网页接力 & 剪贴板秒同步**
  - 手机复制网页链接或通过系统「分享 → 灵犀隔空」发给 Mac 时，Mac 端自动写入系统剪贴板并**自动在默认浏览器弹开该网页**，附带 macOS 系统通知。
- **免扫码发现 + 传输后登记「我的联络人」**
  - Mac 通过 UDP 45876 广播 + Bonjour（`_airbridge._tcp.`）自动宣告在线，安卓首页自动发现附近设备。
  - 首次传完文件后可一键登记为永久「我的联络人」，后续置顶显示、免确认自动接收。
- **纯局域网隐私安全**
  - 所有文件仅在本地局域网传输，**不经过任何第三方云服务器**。

---

## 工作原理与文件存储位置

```text
   ┌──────────────┐   主动出站推送 / 反向拉取    ┌──────────────────┐   局域网 HTTP + SSE   ┌──────────────┐
   │  Android App │ ◄─────────────────────────► │    Mac mini      │ ◄───────────────────► │    iPhone    │
   │ (Kotlin APK) │  (纯出站，开 VPN 也双向通)   │ (原生 Swift 软件) │   (桌面图标，零安装)   │ (Safari PWA) │
   └──────────────┘                             └──────────────────┘                       └──────────────┘
```

- **手机上传的文件去哪了？**
  - 手机（iPhone 或 Android）传给 Mac 的文件，会原样无损保存在 Mac 本地的 **`~/Downloads/AirBridge`**（访达 → 下载 → AirBridge）目录，并同步出现在「三端共享收件箱」中（仅索引路径，不复制第二份），另一台手机可直接从 Mac 领走存入相册。
- **Mac 发送的文件会复制吗？**
  - **不会。** Mac 发送本地文件采用零拷贝直读原文件流，不占用额外磁盘空间。
- **离开家里 Wi-Fi 还能下载吗？**
  - **默认不能。** 本软件为纯局域网私有架构，手机离开本地局域网后无法访问内网 IP（保证数据零外泄）。
  - *进阶远程访问*：如确有外出远程访问 Mac 文件的需求，可在 Mac 与手机上同时安装免费异地组网工具（如 Tailscale / ZeroTier），连接组网后的虚拟内网 IP（如 `http://100.x.x.x:8766`）即可安全点对点直连。

---

## 快速安装与使用

### 1. macOS 端安装
- **方式 A（直接下载）**：前往仓库 [Releases](../../releases/latest) 下载 `AirBridge-macOS.dmg`，双击挂载后将 **`灵犀隔空.app`** 拖入 `Applications` 即可运行（无需开发者签名）。
- **方式 B（本机源码编译，需 Apple Command Line Tools）**：
  ```bash
  chmod +x macos-app/build_mac_app.sh
  ./macos-app/build_mac_app.sh
  cp -R "macos-app/build/灵犀隔空.app" /Applications/ && open "/Applications/灵犀隔空.app"
  ```
- *建议*：在 macOS **系统设置 → 通用 → 登录项与扩展** 中添加「灵犀隔空」，开机自动静默驻留顶部菜单栏。

### 1.5 Windows 端安装（Windows 10 / 11）
- 前往仓库 [Releases](../../releases/latest) 直接下载 **`AirBridge-Windows.exe`**（独立单文件，无需安装 .NET 运行库，双击即可运行）。
- 首次启动如弹出 **Windows Defender 防火墙** 提示，请勾选 **「专用网络」** 并点击 **「允许访问」**。
- 收到手机发来的文件默认无损保存在 `%USERPROFILE%\Downloads\AirBridge`（下载\AirBridge），发送电脑本地文件同样为**零拷贝**，关闭窗口自动缩小到右下角托盘继续待命。

### 2. Android 端安装
1. 在安卓手机浏览器打开仓库 [Releases](../../releases/latest)，下载 **`AirBridge-latest.apk`** 并安装。
   - *三星手机提示*：若系统拦截第三方安装，请在「设置 → 安全和隐私 → 自动拦截程序」临时关闭后再安装；跨构建升级若提示签名冲突，先卸载旧版再安装即可。
2. 首次打开允许通知权限，确保处于同一 Wi-Fi 下，首页会自动搜到在线的 Mac，即可直接点击顶部 **「媒体 / 文件 / 文字 / 剪贴板」** 发送。

### 3. iPhone 端配置（零安装）
1. 用 **iPhone 系统相机** 扫描 Mac 端「灵犀隔空」左侧二维码，或在 **Safari 普通标签页** 输入左侧显示的局域网地址（如 `http://192.168.x.x:8766`）。
2. 点 Safari 底部中间的 **分享按钮 →「添加到主屏幕」**，之后点桌面图标即可与 Mac、Android 双向无损传图与收发文件。
   - *原片保留提示*：iPhone Safari 选相册图片时，点击相册选择器左下角 **「选项 → 格式选当前」** 可避免 iOS 系统自动把 HEIC 转成 JPEG。

---

## 工程目录结构

```text
AirBridge/
├── .github/workflows/build-apk.yml   # GitHub Actions 云端自动构建 APK / DMG 并发布 Releases
├── app/                              # Android 原生工程 (Kotlin + Jetpack Compose)
│   └── src/main/java/com/airbridge/app/
│       ├── MainActivity.kt           # 入口与系统分享菜单 (ACTION_SEND / SEND_MULTIPLE) 接收
│       ├── data/ContactRepository.kt # 联络人、零拷贝出站记录与状态持久化
│       ├── net/HttpBridgeServer.kt   # 流式 HTTP/1.1 + SSE 服务端
│       ├── net/LanDiscoveryManager.kt# UDP 45876 + NsdManager 局域网设备发现与推送
│       ├── net/MacHubSyncClient.kt   # 出站 SSE 反向拉取客户端（兼容手机 VPN）
│       ├── net/MdnsResponder.kt      # Bonjour / mDNS 广播
│       ├── net/MediaSaver.kt         # 无损流式写入 Android 系统相册 / 下载目录
│       ├── service/AirBridgeService.kt # 前台常驻保活服务
│       └── ui/AirBridgeScreen.kt     # Jetpack Compose 主界面
├── macos-app/                        # macOS 原生工程 (SwiftUI + AppKit, arm64)
│   ├── build_mac_app.sh              # 一键编译、生成图标与打包 灵犀隔空.app
│   └── Sources/
│       ├── AirBridgeMacApp.swift     # 应用入口与顶部菜单栏常驻
│       ├── ContentView.swift         # 原生桌面拖拽、二维码、三端共享与设置界面
│       ├── NetworkEngine.swift       # POSIX HTTP/SSE 服务端、UDP/Bonjour 与安卓直推
│       ├── AppStore.swift            # 零拷贝文件索引、联络人与三端共享池状态管理
│       └── WebClientHtml.swift       # 内嵌 iPhone / 手机端零安装 PWA 网页
├── windows-app/                      # Windows 原生工程 (.NET 8 WinForms 单文件 EXE)
│   ├── AirBridgeWin.csproj           # 单文件自包含打包配置 (win-x64)
│   ├── Program.cs                    # 应用入口
│   ├── MainForm.cs                   # 原生桌面 UI、拖拽、二维码与系统托盘常驻
│   ├── NetworkEngine.cs              # TCP HTTP/SSE 服务端、UDP 45876 发现与网址自动弹开
│   ├── AppStore.cs                   # 零拷贝文件索引、联络人与三端共享池状态管理
│   └── WebClientHtml.cs              # 内嵌 iPhone / 手机端零安装 PWA 网页
├── macos/
│   ├── airbridge_mac.py              # 轻量命令行版 macOS 自动发现接收端（Python 3 零依赖）
│   └── airbridge-send.sh             # macOS 终端 / 访达快速发送脚本
└── preview_server.py                 # 零依赖 Python 3 本地联调模拟服务器
```

---

## 自动化构建说明

推送至 `main` 分支后，GitHub Actions（[`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)）会自动编译最新安卓安装包并更新至 `latest` Release，方便手机端始终通过固定链接获取最新版本。
